/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Android Web Search + AI lyrics extractor:
 * 1. Track-keyed local cache (`cacheDir/web-ai-lyrics`)
 * 2. Parallel DuckDuckGo + Genius + Bandcamp + Letras + Musixmatch + Hebrew hubs search
 * 3. HTML block extraction via [AndroidHtmlLyricsBlocks]
 * 4. In-process mmBERT line classification via [AndroidMmBertLyricsClassifier] (Dawn WebGPU)
 * 5. Optional Mini-Jev 1-2 hop link navigation on hub/search/artist/album pages
 */
class AndroidWebAiLyricsExtractor(
    private val searchClient: AndroidWebLyricsSearchClient,
    private val cacheDirectory: File,
    private val classifier: LyricsBlockClassifier,
    private val linkScorer: LyricsLinkScorer? = null,
    private val modelVersion: String = AndroidLyricsAiModels.LYRICS_EXTRACTOR.version,
    private val maxPagesToInspect: Int = 6,
    private val maxBlocksPerPage: Int = 14,
    private val maxLinkHops: Int = 2,
    private val minOriginalConfidence: Double = 0.55,
) {
    private data class CrawlCandidate(
        val url: String,
        val hop: Int,
        val isHubPage: Boolean,
    )

    suspend fun fetchLyrics(artist: String, title: String): String =
        withContext(Dispatchers.IO) {
            val cleanArtist = artist.trim()
            val cleanTitle = title.trim()
            if (cleanTitle.isEmpty()) return@withContext ""
            readCached(cleanArtist, cleanTitle)?.let { return@withContext it }

            val hits = searchClient.search(cleanArtist, cleanTitle, maxResults = maxPagesToInspect)
            if (hits.isEmpty()) return@withContext ""

            var bestPartialOrig: Pair<Int, String>? = null
            var bestAltFallback: Pair<Double, String>? = null
            val cleanedRawTitle = AndroidWebLyricsSearchClient.cleanSearchTitle(cleanTitle)
            val (effectiveArtist, effectiveTitle) = AndroidWebLyricsSearchClient.splitEmbeddedArtistTitle(
                cleanArtist,
                cleanedRawTitle,
            )
            val targetNonLatinScript = AndroidLyricsQualityScorer.dominantNonLatinScript("$effectiveTitle $effectiveArtist")
            val effectiveTitleScript = AndroidLyricsQualityScorer.dominantNonLatinScript(effectiveTitle)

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

                val page = AndroidHtmlLyricsBlocks.extract(html, finalUrl, maxBlocks = 48, minChars = 24)
                val decodedUrl = runCatching { URLDecoder.decode(finalUrl, "UTF-8") }.getOrDefault(finalUrl)
                val titleLooksCompatible = when {
                    page.pageTitle.isBlank() -> true
                    effectiveTitleScript != null &&
                        AndroidLyricsQualityScorer.dominantNonLatinScript(page.pageTitle) == effectiveTitleScript ->
                        AndroidLyricsQualityScorer.titlesCompatible(effectiveTitle, page.pageTitle)
                    else ->
                        AndroidLyricsQualityScorer.titlesCompatible(effectiveTitle, page.pageTitle) ||
                            (effectiveTitleScript == null && AndroidLyricsQualityScorer.titlesCompatible(effectiveTitle, decodedUrl))
                }

                val isHub = candidate.isHubPage || AndroidWebLyricsSearchClient.isLikelyHubUrl(finalUrl)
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
                            val windows = AndroidHtmlLyricsBlocks.formatLineWindows(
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
                                            .joinToString("\n\n") { lines -> lines.joinToString("\n") }
                                            .trim()
                                        val lineCount = coherentOrigBlocks.sumOf { it.size }
                                        val looksTruncated = (verbatim.endsWith("...") || verbatim.endsWith("…")) && lineCount < 12
                                        if (verbatim.length >= 60) {
                                            if (!looksTruncated && lineCount >= 8 && verbatim.length >= 220) {
                                                writeCache(cleanArtist, cleanTitle, verbatim, finalUrl)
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
                                            .joinToString("\n\n") { lines -> lines.joinToString("\n") }
                                            .trim()
                                        val avgConf = altByBlock.values.flatten().map { it.second }.average()
                                        if (verbatimAlt.length >= 60 && (bestAltFallback == null || avgConf > bestAltFallback.first)) {
                                            bestAltFallback = avgConf to verbatimAlt
                                        }
                                    }
                                } else {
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
                                    val selectedOrig = blockPairs.filter { (_, s) -> s.label == 1 && s.originalLyrics >= minOriginalConfidence }
                                    if (selectedOrig.isNotEmpty()) {
                                        val verbatim = selectedOrig.joinToString("\n\n") { (b, _) -> b.text }.trim()
                                        if (verbatim.length >= 60) {
                                            writeCache(cleanArtist, cleanTitle, verbatim, finalUrl)
                                            return@withContext verbatim
                                        }
                                    }
                                    val selectedAlt = blockPairs.filter { (_, s) -> s.label == 2 && s.altLyrics >= 0.65 }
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

                if (linkScorer != null && isHub && candidate.hop < maxLinkHops && inspectedCount < maxPagesToInspect) {
                    val links = AndroidHtmlLyricsBlocks.extractLinks(html, finalUrl, maxLinks = 224)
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
                            Timber.tag(LOG_TAG).w(err, "Mini-Jev link-score failed for %s", finalUrl)
                        }.getOrDefault(emptyList())

                        if (linkScores.size == links.size) {
                            val paired = links.zip(linkScores)
                            val directSongs = paired
                                .filter { (_, s) -> s.pSong >= 0.55 }
                                .sortedByDescending { (_, s) -> s.pSong }
                                .take(2)
                            if (directSongs.isNotEmpty()) {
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
                writeCache(cleanArtist, cleanTitle, bestOrig, "partial-fallback")
                return@withContext bestOrig
            }

            val fallback = bestAltFallback?.second.orEmpty()
            if (fallback.isNotEmpty()) {
                writeCache(cleanArtist, cleanTitle, fallback, "alt-fallback")
            }
            fallback
        }

    private fun selectCoherentBlocks(
        byBlock: Map<Int, List<Pair<String, Double>>>,
        targetNonLatinScript: AndroidLyricsQualityScorer.NonLatinScript?,
        minBlockMeanConfidence: Double,
    ): List<List<String>> {
        if (byBlock.isEmpty()) return emptyList()
        data class ScoredBlock(val lines: List<String>, val meanConf: Double, val chars: Int)

        val candidates = byBlock.values.mapNotNull { entries ->
            if (entries.isEmpty()) return@mapNotNull null
            val texts = entries.map { it.first }
            val joined = texts.joinToString("\n")
            if (targetNonLatinScript != null) {
                val blockScript = AndroidLyricsQualityScorer.dominantNonLatinScript(joined)
                if (blockScript != targetNonLatinScript) return@mapNotNull null
            }
            val meanConf = entries.map { it.second }.average()
            if (meanConf < minBlockMeanConfidence) return@mapNotNull null
            ScoredBlock(lines = texts, meanConf = meanConf, chars = joined.length)
        }
        if (candidates.isEmpty()) return emptyList()

        val maxLines = candidates.maxOf { it.lines.size }
        val filtered = if (maxLines >= 6) {
            candidates.filter { it.lines.size >= 4 || (it.lines.size >= 2 && it.meanConf >= 0.90 && it.chars >= 60) }
        } else {
            candidates
        }
        return (if (filtered.isNotEmpty()) filtered else candidates).map { it.lines }
    }

    private fun cacheDir(): File = File(cacheDirectory, "web-ai-lyrics")

    private fun cacheVersionTag(): String = "$modelVersion+$CACHE_WINDOW_TAG"

    private fun cacheFile(artist: String, title: String): File {
        val rawKey = "${artist.lowercase()}\u0000${title.lowercase()}\u0000${cacheVersionTag()}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawKey.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            .take(32)
        return File(cacheDir(), "$digest.json")
    }

    private fun readCached(artist: String, title: String): String? {
        val file = cacheFile(artist, title)
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            if (json.optString("modelVersion") != cacheVersionTag()) return@runCatching null
            json.optString("lyrics").takeIf(String::isNotBlank)
        }.getOrNull()
    }

    private fun writeCache(artist: String, title: String, lyrics: String, sourceUrl: String) {
        runCatching {
            val file = cacheFile(artist, title)
            file.parentFile?.mkdirs()
            val payload = JSONObject()
                .put("modelVersion", cacheVersionTag())
                .put("sourceUrl", sourceUrl)
                .put("lyrics", lyrics)
            val part = File(file.parentFile, ".${file.name}.${System.nanoTime()}.part")
            part.writeText(payload.toString(), Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!part.renameTo(file)) {
                part.copyTo(file, overwrite = true)
                part.delete()
            }
        }.onFailure { err ->
            Timber.tag(LOG_TAG).w(err, "Failed to write web-ai lyrics cache")
        }
    }

    private companion object {
        const val LOG_TAG = "WebAiLyrics"
        const val CACHE_WINDOW_TAG = "win8c360"
    }
}
