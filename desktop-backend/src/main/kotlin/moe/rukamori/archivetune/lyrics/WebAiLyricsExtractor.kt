/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.desktop.platform.DesktopModelBundle
import moe.rukamori.archivetune.desktop.platform.DesktopModelRuntime
import moe.rukamori.archivetune.desktop.platform.DesktopModels
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

data class LineClassificationScore(
    val text: String,
    val notLyrics: Double,
    val originalLyrics: Double,
    val altLyrics: Double,
    val label: Int,
)

data class BlockClassificationScore(
    val notLyrics: Double,
    val originalLyrics: Double,
    val altLyrics: Double,
    val label: Int,
    val lines: List<LineClassificationScore> = emptyList(),
)

data class LinkDecisionScore(
    val pSkip: Double,
    val pContainer: Double,
    val pSong: Double,
    val label: Int,
)

fun interface LyricsLinkScorer {
    suspend fun score(
        artist: String,
        title: String,
        pageTitle: String,
        pageUrl: String,
        links: List<HtmlPageLink>,
    ): List<LinkDecisionScore>
}

fun interface LyricsBlockClassifier {
    suspend fun classify(inputs: List<String>): List<BlockClassificationScore>
}

/**
 * Web Search + AI lyrics provider.
 *
 * Pipeline:
 * 1. Check track-keyed local cache (keyed by artist, title, and model version).
 * 2. Search DuckDuckGo via `:curl-impersonate` (Chrome 136 TLS/HTTP2) with localized keywords.
 * 3. Fetch top candidate result pages via `:curl-impersonate` (Chrome 136).
 * 4. Parse HTML into clean numbered text blocks via [HtmlLyricsBlocks].
 * 5. Classify blocks with ArchiveTune's fine-tuned multilingual mmBERT ONNX model via
 *    `archivetune-model-runner lyrics-extract` (cancellable on track change).
 * 6. Extract exact verbatim `ORIGINAL_LYRICS` blocks (zero LLM hallucination!).
 */
class WebAiLyricsExtractor(
    private val searchClient: DuckDuckGoLyricsSearchClient,
    private val cacheDirectory: Path,
    private val classifier: LyricsBlockClassifier,
    private val linkScorer: LyricsLinkScorer? = null,
    private val modelVersion: String = DesktopModels.LYRICS_EXTRACTOR.version,
    private val maxPagesToInspect: Int = 6,
    private val maxBlocksPerPage: Int = 14,
    private val maxLinkHops: Int = 2,
    private val minOriginalConfidence: Double = 0.55,
    private val onDiagnostic: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private data class CrawlCandidate(
        val url: String,
        val hop: Int,
        val isHubPage: Boolean,
    )

    suspend fun fetchLyrics(request: LyricsRequest): String =
        withContext(Dispatchers.IO) {
            val normalized = request.normalized()
            readCached(normalized)?.let { return@withContext it }

            val hits = searchClient.search(normalized, maxResults = maxPagesToInspect)
            if (hits.isEmpty()) return@withContext ""

            var bestPartialOrig: Pair<Int, String>? = null
            var bestAltFallback: Pair<Double, String>? = null
            val cleanedRawTitle = DuckDuckGoLyricsSearchClient.cleanSearchTitle(normalized.title)
            val (effectiveArtist, effectiveTitle) = DuckDuckGoLyricsSearchClient.splitEmbeddedArtistTitle(
                normalized.artist,
                cleanedRawTitle,
            )
            val targetNonLatinScript = LyricsResultQualityScorer.dominantNonLatinScript("$effectiveTitle $effectiveArtist")
            val effectiveTitleScript = LyricsResultQualityScorer.dominantNonLatinScript(effectiveTitle)

            val queue = ArrayDeque<CrawlCandidate>()
            val visited = HashSet<String>()
            for (hit in hits) {
                queue.addLast(CrawlCandidate(url = hit.url, hop = 0, isHubPage = hit.isHubPage))
            }

            var inspectedCount = 0
            while (queue.isNotEmpty() && inspectedCount < maxPagesToInspect) {
                currentCoroutineContext().ensureActive()
                val candidate = queue.removeFirst()
                val normUrl = candidate.url.substringBefore('#').trimEnd('/')
                if (!visited.add(normUrl)) continue
                inspectedCount += 1

                val fetched = searchClient.fetchHtml(candidate.url) ?: continue
                val (finalUrl, html) = fetched
                visited.add(finalUrl.substringBefore('#').trimEnd('/'))

                val page = HtmlLyricsBlocks.extract(html, finalUrl, maxBlocks = 48, minChars = 24)
                val decodedUrl = runCatching { java.net.URLDecoder.decode(finalUrl, StandardCharsets.UTF_8) }.getOrDefault(finalUrl)
                val titleLooksCompatible = when {
                    page.pageTitle.isBlank() -> true
                    // When the page title is in the same non-Latin script as the requested song title,
                    // enforce strict title compatibility against effectiveTitle — NEVER let an ASCII URL
                    // bypass a same-script mismatch (which previously allowed e.g. Shironet's "חד גדיא"!).
                    effectiveTitleScript != null &&
                        LyricsResultQualityScorer.dominantNonLatinScript(page.pageTitle) == effectiveTitleScript ->
                        LyricsResultQualityScorer.titlesCompatible(effectiveTitle, page.pageTitle)
                    else ->
                        LyricsResultQualityScorer.titlesCompatible(effectiveTitle, page.pageTitle) ||
                            (effectiveTitleScript == null && LyricsResultQualityScorer.titlesCompatible(effectiveTitle, decodedUrl))
                }

                val isHub = candidate.isHubPage || DuckDuckGoLyricsSearchClient.isLikelyHubUrl(finalUrl)
                // Direct extraction on compatible non-hub pages (or any hopped song page)
                if (!isHub && titleLooksCompatible) {
                    val candidates = page.blocks
                        .filter { it.lineCount >= 2 && (it.linkRatio < 0.70 || it.lineCount >= 6) }
                        .sortedByDescending { block ->
                            (if (block.lineCount >= 6) 1200 else if (block.lineCount >= 4) 800 else 0) +
                                (if (block.charCount >= 100) 500 else 0) +
                                block.lineCount.coerceAtMost(80) * 12 -
                                (if (block.lineCount < 6) (block.linkRatio * 300).toInt() else 0)
                        }
                        .take(maxBlocksPerPage)
                        .sortedBy { it.index }

                    if (candidates.isNotEmpty()) {
                        val windowedInputs = mutableListOf<Pair<HtmlTextBlock, String>>()
                        for (block in candidates) {
                            val windows = HtmlLyricsBlocks.formatLineWindows(
                                artist = effectiveArtist,
                                title = effectiveTitle,
                                pageTitle = page.pageTitle,
                                urlHost = page.urlHost,
                                block = block,
                            )
                            for (w in windows) {
                                windowedInputs += block to w
                            }
                        }

                        if (windowedInputs.isNotEmpty()) {
                            currentCoroutineContext().ensureActive()
                            val scores = classifier.classify(windowedInputs.map { it.second })
                            if (scores.size == windowedInputs.size) {
                                val hasLinePredictions = scores.any { it.lines.isNotEmpty() }
                                if (hasLinePredictions) {
                                    val origByBlock = LinkedHashMap<Int, MutableList<Pair<String, Double>>>()
                                    val altByBlock = LinkedHashMap<Int, MutableList<Pair<String, Double>>>()

                                    for ((idx, pair) in windowedInputs.withIndex()) {
                                        val (block, _) = pair
                                        val score = scores[idx]
                                        for (ln in score.lines) {
                                            when {
                                                ln.label == 1 && ln.originalLyrics >= minOriginalConfidence ->
                                                    origByBlock.getOrPut(block.index) { mutableListOf() }.add(ln.text to ln.originalLyrics)
                                                ln.label == 2 && ln.altLyrics >= 0.65 ->
                                                    altByBlock.getOrPut(block.index) { mutableListOf() }.add(ln.text to ln.altLyrics)
                                            }
                                        }
                                    }

                                    val coherentOrigBlocks = selectCoherentBlocks(
                                        byBlock = origByBlock,
                                        targetNonLatinScript = targetNonLatinScript,
                                        minBlockMeanConfidence = 0.70,
                                    )
                                    if (coherentOrigBlocks.isNotEmpty()) {
                                        val verbatim = coherentOrigBlocks
                                            .map { lines -> lines.joinToString("\n") }
                                            .joinToString("\n\n")
                                            .trim()
                                        val lineCount = coherentOrigBlocks.sumOf { it.size }
                                        val looksTruncated = (verbatim.endsWith("...") || verbatim.endsWith("…")) && lineCount < 12
                                        if (verbatim.length >= 60) {
                                            if (!looksTruncated && lineCount >= 8 && verbatim.length >= 220) {
                                                writeCache(normalized, verbatim, finalUrl)
                                                return@withContext verbatim
                                            }
                                            if (bestPartialOrig == null || verbatim.length > bestPartialOrig.first) {
                                                bestPartialOrig = verbatim.length to verbatim
                                            }
                                        }
                                    }

                                    val coherentAltBlocks = selectCoherentBlocks(
                                        byBlock = altByBlock,
                                        targetNonLatinScript = null,
                                        minBlockMeanConfidence = 0.70,
                                    )
                                    if (coherentAltBlocks.isNotEmpty()) {
                                        val verbatimAlt = coherentAltBlocks
                                            .map { lines -> lines.joinToString("\n") }
                                            .joinToString("\n\n")
                                            .trim()
                                        val avgConf = altByBlock.values.flatten().map { it.second }.average()
                                        if (verbatimAlt.length >= 60 && (bestAltFallback == null || avgConf > bestAltFallback.first)) {
                                            bestAltFallback = avgConf to verbatimAlt
                                        }
                                    }
                                } else {
                                    // Backward compatibility for block-level v2 classifiers (and block-level tests)
                                    val byBlock = LinkedHashMap<Int, Pair<HtmlTextBlock, MutableList<BlockClassificationScore>>>()
                                    for ((idx, pair) in windowedInputs.withIndex()) {
                                        byBlock.getOrPut(pair.first.index) { pair.first to mutableListOf() }.second += scores[idx]
                                    }
                                    val blockPairs = byBlock.values.map { (block, blockScores) ->
                                        val bestOrig = blockScores.maxBy { it.originalLyrics }
                                        val bestAlt = blockScores.maxBy { it.altLyrics }
                                        val aggregate = when {
                                            blockScores.any { it.label == 1 && it.originalLyrics >= minOriginalConfidence } -> bestOrig
                                            blockScores.any { it.label == 2 && it.altLyrics >= 0.65 } -> bestAlt
                                            else -> blockScores.first()
                                        }
                                        block to aggregate
                                    }
                                    val selectedOrig = blockPairs
                                        .filter { (_, s) -> s.label == 1 && s.originalLyrics >= minOriginalConfidence }
                                    if (selectedOrig.isNotEmpty()) {
                                        val verbatim = selectedOrig.joinToString("\n\n") { (b, _) -> b.text }.trim()
                                        if (verbatim.length >= 60) {
                                            writeCache(normalized, verbatim, finalUrl)
                                            return@withContext verbatim
                                        }
                                    }

                                    val selectedAlt = blockPairs
                                        .filter { (_, s) -> s.label == 2 && s.altLyrics >= 0.65 }
                                    if (selectedAlt.isNotEmpty()) {
                                        val verbatimAlt = selectedAlt.joinToString("\n\n") { (b, _) -> b.text }.trim()
                                        val avgConf = selectedAlt.map { (_, s) -> s.altLyrics }.average()
                                        if (verbatimAlt.length >= 60 && (bestAltFallback == null || avgConf > bestAltFallback.first)) {
                                            bestAltFallback = avgConf to verbatimAlt
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Mini-Jev System-1 Link Navigation: run ONLY on hub/search/artist/album pages
                // (never waste hops crawling out of unrelated song pages).
                if (linkScorer != null && isHub && candidate.hop < maxLinkHops && inspectedCount < maxPagesToInspect) {
                    val links = HtmlLyricsBlocks.extractLinks(html, finalUrl, maxLinks = 224)
                        .filter { it.href.substringBefore('#').trimEnd('/') !in visited }
                    if (links.isNotEmpty()) {
                        val linkScores = runCatching {
                            linkScorer.score(
                                artist = effectiveArtist,
                                title = effectiveTitle,
                                pageTitle = page.pageTitle,
                                pageUrl = finalUrl,
                                links = links,
                            )
                        }.onFailure { err ->
                            if (err is CancellationException) throw err
                            onDiagnostic("Mini-Jev link-score failed for $finalUrl", err)
                        }.getOrDefault(emptyList())

                        if (linkScores.size == links.size) {
                            val paired = links.zip(linkScores)
                            val directSongs = paired
                                .filter { (_, s) -> s.pSong >= 0.55 }
                                .sortedByDescending { (_, s) -> s.pSong }
                                .take(2)
                            if (directSongs.isNotEmpty()) {
                                // Push direct song pages to the front of the queue so we follow them next!
                                for ((lk, _) in directSongs.asReversed()) {
                                    queue.addFirst(CrawlCandidate(url = lk.href, hop = candidate.hop + 1, isHubPage = false))
                                }
                            } else if (candidate.hop == 0) {
                                val containers = paired
                                    .filter { (_, s) -> s.pContainer >= 0.55 }
                                    .sortedByDescending { (_, s) -> s.pContainer }
                                    .take(2)
                                for ((lk, _) in containers) {
                                    queue.addLast(CrawlCandidate(url = lk.href, hop = candidate.hop + 1, isHubPage = true))
                                }
                            }
                        }
                    }
                }
            }

            val bestOrig = bestPartialOrig?.second.orEmpty()
            if (bestOrig.isNotEmpty()) {
                writeCache(normalized, bestOrig, "partial-fallback")
                return@withContext bestOrig
            }

            val fallback = bestAltFallback?.second.orEmpty()
            if (fallback.isNotEmpty()) {
                writeCache(normalized, fallback, "alt-fallback")
            }
            fallback
        }

    /**
     * Filters per-block line-level predictions so small unrelated UI/footer blocks (e.g. a 2-line
     * print tooltip or comment-report banner) are not glued onto the actual lyrics container.
     */
    private fun selectCoherentBlocks(
        byBlock: Map<Int, List<Pair<String, Double>>>,
        targetNonLatinScript: LyricsResultQualityScorer.NonLatinScript?,
        minBlockMeanConfidence: Double,
    ): List<List<String>> {
        if (byBlock.isEmpty()) return emptyList()
        data class ScoredBlock(val lines: List<String>, val meanConf: Double, val chars: Int)

        val candidates = byBlock.values.mapNotNull { entries ->
            if (entries.isEmpty()) return@mapNotNull null
            val texts = entries.map { it.first }
            val joined = texts.joinToString("\n")
            if (targetNonLatinScript != null) {
                val blockScript = LyricsResultQualityScorer.dominantNonLatinScript(joined)
                if (blockScript != targetNonLatinScript) return@mapNotNull null
            }
            val meanConf = entries.map { it.second }.average()
            if (meanConf < minBlockMeanConfidence) return@mapNotNull null
            ScoredBlock(lines = texts, meanConf = meanConf, chars = joined.length)
        }
        if (candidates.isEmpty()) return emptyList()

        val maxLines = candidates.maxOf { it.lines.size }
        val filtered = if (maxLines >= 6) {
            // Once a substantial lyrics container exists, drop tiny 1-3 line side-blocks unless very high confidence
            candidates.filter { it.lines.size >= 4 || (it.lines.size >= 2 && it.meanConf >= 0.90 && it.chars >= 60) }
        } else {
            candidates
        }
        return (if (filtered.isNotEmpty()) filtered else candidates).map { it.lines }
    }

    private fun cacheDir(): Path = cacheDirectory.resolve("web-ai-lyrics")

    private fun cacheVersionTag(): String = "$modelVersion+$CACHE_WINDOW_TAG"

    private fun cacheFile(request: LyricsRequest): Path {
        val rawKey = "${request.artist.lowercase()}\u0000${request.title.lowercase()}\u0000${cacheVersionTag()}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawKey.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return cacheDir().resolve("$digest.json")
    }

    private fun readCached(request: LyricsRequest): String? {
        val path = cacheFile(request)
        if (!Files.isRegularFile(path)) return null
        return runCatching {
            val json = JSONObject(Files.readString(path, StandardCharsets.UTF_8))
            if (json.optString("modelVersion") != cacheVersionTag()) return@runCatching null
            json.optString("lyrics").takeIf(String::isNotBlank)
        }.getOrNull()
    }

    private fun writeCache(request: LyricsRequest, lyrics: String, sourceUrl: String) {
        runCatching {
            val path = cacheFile(request)
            Files.createDirectories(path.parent)
            val payload = JSONObject()
                .put("modelVersion", cacheVersionTag())
                .put("sourceUrl", sourceUrl)
                .put("lyrics", lyrics)
            val part = path.resolveSibling(".${path.fileName}.part")
            Files.writeString(part, payload.toString(), StandardCharsets.UTF_8)
            Files.move(part, path, StandardCopyOption.REPLACE_EXISTING)
        }.onFailure { err ->
            onDiagnostic("Failed to write web-ai lyrics cache", err)
        }
    }

    companion object {
        private const val CACHE_WINDOW_TAG = "win8c360"
        /**
         * Creates a [LyricsBlockClassifier] backed by ArchiveTune's shared `archivetune-model-runner`
         * (`lyrics-extract` subcommand) and lazy-downloaded/verified [DesktopModels.LYRICS_EXTRACTOR].
         */
        fun createRunnerClassifier(
            modelDirectory: Path,
            cacheDirectory: Path,
            manifestUrl: String,
            bundleProvider: suspend () -> DesktopModelBundle = {
                DesktopModelRuntime.ensureModel(modelDirectory, DesktopModels.LYRICS_EXTRACTOR, manifestUrl)
            },
        ): LyricsBlockClassifier = LyricsBlockClassifier { inputs ->
            if (inputs.isEmpty()) return@LyricsBlockClassifier emptyList()
            withContext(Dispatchers.IO) {
                val runner = DesktopModelRuntime.findRunner()
                    ?: throw IllegalStateException("ArchiveTune model runner is unavailable for lyrics extraction")
                val bundle = bundleProvider()
                val workDir = cacheDirectory.resolve("web-ai-lyrics-tmp")
                Files.createDirectories(workDir)
                val token = "${System.nanoTime()}-${Thread.currentThread().id}"
                val inputFile = workDir.resolve(".$token.in.json")
                val outputFile = workDir.resolve(".$token.out.json")
                try {
                    val reqJson = JSONObject().put("inputs", JSONArray(inputs))
                    Files.writeString(inputFile, reqJson.toString(), StandardCharsets.UTF_8)
                    currentCoroutineContext().ensureActive()

                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8).toString()
                    val builder = ProcessBuilder(
                        runner.toString(),
                        "lyrics-extract",
                        "--model", bundle.model.toString(),
                        "--tokenizer", bundle.asset("tokenizer").toString(),
                        "--input", inputFile.toString(),
                        "--output", outputFile.toString(),
                        "--max-length", "384",
                        "--threads", threads,
                    )
                        .directory(runner.parent?.toFile())
                        .redirectErrorStream(true)
                    DesktopModelRuntime.configureRunnerEnvironment(builder, runner)
                    val process = builder.start()
                    val cancelMonitor = CoroutineScope(currentCoroutineContext()).stopProcessOnCancellation(process)
                    var workerError: String? = null
                    try {
                        BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).useLines { lines ->
                            lines.forEach { line ->
                                val event = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
                                if (event.optString("type") == "error") {
                                    workerError = event.optString("message").takeIf(String::isNotBlank)
                                }
                            }
                        }
                        val exit = process.waitFor()
                        if (exit != 0 || !Files.isRegularFile(outputFile)) {
                            throw IllegalStateException(workerError ?: "lyrics-extract exited with code $exit")
                        }
                    } finally {
                        cancelMonitor.cancel()
                        stopProcess(process)
                    }

                    currentCoroutineContext().ensureActive()
                    val root = JSONObject(Files.readString(outputFile, StandardCharsets.UTF_8))
                    val arr = root.getJSONArray("scores")
                    List(arr.length()) { idx ->
                        val obj = arr.getJSONObject(idx)
                        val linesArr = obj.optJSONArray("lines")
                        val lineScores = if (linesArr != null) {
                            List(linesArr.length()) { lIdx ->
                                val lObj = linesArr.getJSONObject(lIdx)
                                LineClassificationScore(
                                    text = lObj.optString("text"),
                                    notLyrics = lObj.optDouble("not_lyrics", 1.0),
                                    originalLyrics = lObj.optDouble("original_lyrics", 0.0),
                                    altLyrics = lObj.optDouble("alt_lyrics", 0.0),
                                    label = lObj.optInt("label", 0),
                                )
                            }
                        } else {
                            emptyList()
                        }
                        BlockClassificationScore(
                            notLyrics = obj.optDouble("not_lyrics", 1.0),
                            originalLyrics = obj.optDouble("original_lyrics", 0.0),
                            altLyrics = obj.optDouble("alt_lyrics", 0.0),
                            label = obj.optInt("label", 0),
                            lines = lineScores,
                        )
                    }
                } finally {
                    runCatching { Files.deleteIfExists(inputFile) }
                    runCatching { Files.deleteIfExists(outputFile) }
                }
            }
        }

        /**
         * Creates a [LyricsLinkScorer] backed by ArchiveTune's tiny (~3.1 MB) Mini-Jev ONNX model
         * via `archivetune-model-runner link-score`. Gracefully returns empty if the optional model
         * is not installed yet so lyrics extraction still runs cleanly.
         */
        fun createRunnerLinkScorer(
            modelDirectory: Path,
            cacheDirectory: Path,
            manifestUrl: String,
            bundleProvider: suspend () -> DesktopModelBundle? = {
                DesktopModelRuntime.findModel(modelDirectory, DesktopModels.LINK_SCORER)
                    ?: runCatching {
                        if (DesktopModels.LINK_SCORER.sha256.isNotBlank()) {
                            DesktopModelRuntime.ensureModel(modelDirectory, DesktopModels.LINK_SCORER, manifestUrl)
                        } else {
                            null
                        }
                    }.getOrNull()
            },
        ): LyricsLinkScorer = LyricsLinkScorer { artist, title, pageTitle, pageUrl, links ->
            if (links.isEmpty()) return@LyricsLinkScorer emptyList()
            withContext(Dispatchers.IO) {
                val runner = DesktopModelRuntime.findRunner() ?: return@withContext emptyList()
                val bundle = bundleProvider() ?: return@withContext emptyList()
                val workDir = cacheDirectory.resolve("web-ai-lyrics-tmp")
                Files.createDirectories(workDir)
                val token = "jev-${System.nanoTime()}-${Thread.currentThread().id}"
                val inputFile = workDir.resolve(".$token.in.json")
                val outputFile = workDir.resolve(".$token.out.json")
                try {
                    val linksArr = JSONArray()
                    for (lk in links) {
                        linksArr.put(JSONObject().put("text", lk.text).put("href", lk.href))
                    }
                    val reqJson = JSONObject()
                        .put("artist", artist)
                        .put("title", title)
                        .put("page_title", pageTitle)
                        .put("page_url", pageUrl)
                        .put("links", linksArr)
                    Files.writeString(inputFile, reqJson.toString(), StandardCharsets.UTF_8)
                    currentCoroutineContext().ensureActive()

                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4).toString()
                    val builder = ProcessBuilder(
                        runner.toString(),
                        "link-score",
                        "--model", bundle.model.toString(),
                        "--input", inputFile.toString(),
                        "--output", outputFile.toString(),
                        "--threads", threads,
                    )
                        .directory(runner.parent?.toFile())
                        .redirectErrorStream(true)
                    DesktopModelRuntime.configureRunnerEnvironment(builder, runner)
                    val process = builder.start()
                    val cancelMonitor = CoroutineScope(currentCoroutineContext()).stopProcessOnCancellation(process)
                    var workerError: String? = null
                    try {
                        BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).useLines { lines ->
                            lines.forEach { line ->
                                val event = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
                                if (event.optString("type") == "error") {
                                    workerError = event.optString("message").takeIf(String::isNotBlank)
                                }
                            }
                        }
                        val exit = process.waitFor()
                        if (exit != 0 || !Files.isRegularFile(outputFile)) {
                            throw IllegalStateException(workerError ?: "link-score exited with code $exit")
                        }
                    } finally {
                        cancelMonitor.cancel()
                        stopProcess(process)
                    }

                    currentCoroutineContext().ensureActive()
                    val root = JSONObject(Files.readString(outputFile, StandardCharsets.UTF_8))
                    val arr = root.getJSONArray("scores")
                    List(arr.length()) { idx ->
                        val obj = arr.getJSONObject(idx)
                        LinkDecisionScore(
                            pSkip = obj.optDouble("p_skip", 1.0),
                            pContainer = obj.optDouble("p_container", 0.0),
                            pSong = obj.optDouble("p_song", 0.0),
                            label = obj.optInt("label", 0),
                        )
                    }
                } finally {
                    runCatching { Files.deleteIfExists(inputFile) }
                    runCatching { Files.deleteIfExists(outputFile) }
                }
            }
        }

        private fun CoroutineScope.stopProcessOnCancellation(process: Process): Job =
            launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    stopProcess(process)
                }
            }

        private fun stopProcess(process: Process) {
            if (!process.isAlive) return
            runCatching { process.descendants().forEach { it.destroyForcibly() } }
            runCatching { process.destroyForcibly() }
        }
    }
}
