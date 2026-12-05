/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.modelruntime.AndroidOnnxModelContract
import moe.rukamori.archivetune.modelruntime.AndroidOnnxRuntime
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import kotlin.math.exp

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

/**
 * In-process Android Mini-Jev System-1 link scorer (`mini-jev-link-v1.onnx`),
 * exact 1-to-1 Kotlin port of `stem-worker/src/link_score.rs`.
 */
class AndroidMiniJevLinkScorer(
    private val modelStore: AndroidLyricsAiModelStore,
    private val runtime: AndroidOnnxRuntime,
) : LyricsLinkScorer, AutoCloseable {
    private val mutex = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleEvictJob: Job? = null
    @Volatile private var session: OrtSession? = null

    override suspend fun score(
        artist: String,
        title: String,
        pageTitle: String,
        pageUrl: String,
        links: List<HtmlPageLink>,
    ): List<LinkDecisionScore> {
        if (links.isEmpty()) return emptyList()
        return mutex.withLock {
            idleEvictJob?.cancel()
            try {
                val activeSession = ensureSession()
                currentCoroutineContext().ensureActive()
                withContext(Dispatchers.Default) {
                    AndroidMmBertLyricsClassifier.withReducedComputePriority {
                        val n = links.size
                        val batchBytes = LongArray(n * MAX_BYTES)
                        val batchFeats = FloatArray(n * NUM_STRUCT_FEATS)
                        for (i in 0 until n) {
                            val (bytes, feats) = encodeExample(
                                artist = artist,
                                title = title,
                                pageTitle = pageTitle,
                                pageUrl = pageUrl,
                                linkText = links[i].text,
                                linkUrl = links[i].href,
                            )
                            bytes.copyInto(batchBytes, destinationOffset = i * MAX_BYTES)
                            feats.copyInto(batchFeats, destinationOffset = i * NUM_STRUCT_FEATS)
                        }

                        val env = OrtEnvironment.getEnvironment()
                        OnnxTensor.createTensor(env, LongBuffer.wrap(batchBytes), longArrayOf(n.toLong(), MAX_BYTES.toLong())).use { byteTensor ->
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(batchFeats), longArrayOf(n.toLong(), NUM_STRUCT_FEATS.toLong())).use { featTensor ->
                                activeSession.run(
                                    mapOf(
                                        "byte_ids" to byteTensor,
                                        "struct_feats" to featTensor,
                                    ),
                                ).use { result ->
                                    val outTensor = result.get("logits").orElseThrow() as OnnxTensor
                                    val logitsBuf = outTensor.floatBuffer
                                    val logits = FloatArray(n * 3)
                                    logitsBuf.get(logits)
                                    List(n) { i ->
                                        val base = i * 3
                                        val (p0, p1, p2) = softmax3(logits[base], logits[base + 1], logits[base + 2])
                                        val label = when {
                                            p2 >= p1 && p2 >= p0 -> 2
                                            p1 >= p0 -> 1
                                            else -> 0
                                        }
                                        LinkDecisionScore(pSkip = p0, pContainer = p1, pSong = p2, label = label)
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                scheduleIdleEviction()
            }
        }
    }

    private suspend fun ensureSession(): OrtSession {
        session?.let { return it }
        val bundle = modelStore.ensureBundle(AndroidLyricsAiModels.LINK_SCORER)
        val created =
            withContext(Dispatchers.Default) {
                AndroidMmBertLyricsClassifier.withReducedComputePriority {
                    runtime.createFastCpuSession(
                        model = bundle.model,
                        contract =
                            AndroidOnnxModelContract(
                                expectedInputs = setOf("byte_ids", "struct_feats"),
                                expectedOutputs = setOf("logits"),
                            ),
                    )
                }
            }
        session = created
        return created
    }

    private fun scheduleIdleEviction() {
        idleEvictJob?.cancel()
        idleEvictJob =
            idleScope.launch {
                delay(IDLE_EVICT_DELAY_MS)
                mutex.withLock {
                    runCatching { session?.close() }
                    session = null
                }
            }
    }

    override fun close() {
        idleEvictJob?.cancel()
        idleEvictJob = null
        runCatching { session?.close() }
        session = null
    }

    companion object {
        private const val IDLE_EVICT_DELAY_MS = 90_000L
        const val MAX_BYTES = 256
        const val NUM_STRUCT_FEATS = 16
        private const val PAD_ID = 0L
        private const val CLS_ID = 1L
        private const val SEP_ID = 2L

        private val SONG_URL_HINTS = listOf(
            "lyrics", "lyric", "/track/", "/song/", "/songs/", "wrkid=", "/tabs/songs/",
            "מילים", "שיר", "歌詞", "가사", "letra", "paroles", "текст", "كلمات",
        )
        private val CONTAINER_HINTS = listOf(
            "/album/", "/albums/", "/artist/", "/artists/", "/artist?", "/band/",
            "/music", "/discography", "prfid=", "discography", "album", "אלבום", "אמן",
        )
        private val NAV_JUNK_HINTS = listOf(
            "login", "log in", "sign in", "sign up", "signup", "register", "privacy",
            "terms", "cookie", "about", "contact", "help", "faq", "merch", "/merch",
            "store", "cart", "checkout", "subscribe", "/tag/", "/tags/", "/genre/",
            "facebook.com", "twitter.com", "x.com/", "instagram.com", "tiktok.com",
            "youtube.com", "youtu.be", "spotify.com", "music.apple.com", "soundcloud.com",
            "missingsong", "הוסף שיר", "התחבר", "תקנון", "פרטיות", "צור קשר", "ראשי",
        )
        private val ALT_VERSION_TERMS = listOf(
            "remix", "cover", "instrumental", "karaoke", "live", "slowed", "reverb",
            "nightcore", "acoustic", "translation", "romanized", "רמיקס", "קאבר", "תרגום",
        )
        private val NOISE_PREFIXES = listOf(
            "official", "lyric", "audio", "video", "hd", "hq", "4k", "best version",
            "full version", "unreleased", "leaked", "leak", "remaster", "clean",
            "explicit", "feat", "ft.", "prod",
        )

        private fun softmax3(a: Float, b: Float, c: Float): Triple<Double, Double, Double> {
            val m = maxOf(a, b, c).toDouble()
            val ea = exp(a.toDouble() - m)
            val eb = exp(b.toDouble() - m)
            val ec = exp(c.toDouble() - m)
            val sum = (ea + eb + ec).coerceAtLeast(1e-12)
            return Triple(ea / sum, eb / sum, ec / sum)
        }

        internal fun encodeExample(
            artist: String,
            title: String,
            pageTitle: String,
            pageUrl: String,
            linkText: String,
            linkUrl: String,
        ): Pair<LongArray, FloatArray> {
            val cleanTitle = stripTitleNoise(title)
            val cleanArtist = artist.trim()

            val (pageHost, pagePq, _) = urlHostAndPath(pageUrl)
            val (linkHost, linkPq, linkDepth) = urlHostAndPath(linkUrl)

            val s1 = "$cleanArtist | $cleanTitle"
            val s2 = "${pageTitle.trim()} | $pageHost$pagePq"
            val s3 = "${linkText.trim()} | $linkHost$linkPq"

            val byteIds = LongArray(MAX_BYTES) { PAD_ID }
            var pos = 0
            byteIds[pos++] = CLS_ID
            for (b in s1.toByteArray(StandardCharsets.UTF_8).take(72)) {
                byteIds[pos++] = (b.toInt() and 0xFF).toLong() + 3L
            }
            byteIds[pos++] = SEP_ID
            for (b in s2.toByteArray(StandardCharsets.UTF_8).take(72)) {
                byteIds[pos++] = (b.toInt() and 0xFF).toLong() + 3L
            }
            byteIds[pos++] = SEP_ID
            for (b in s3.toByteArray(StandardCharsets.UTF_8).take(108)) {
                if (pos >= MAX_BYTES) break
                byteIds[pos++] = (b.toInt() and 0xFF).toLong() + 3L
            }

            val tWords = normalizeWords(cleanTitle)
            val aWords = normalizeWords(cleanArtist)
            val tCompact = tWords.joinToString(" ")
            val tSlug = tWords.joinToString("-")
            val tNospace = tWords.joinToString("")

            val anchorNorm = stripDiacriticsAndLower(linkText)
            val anchorWordsVec = normalizeWords(linkText)
            val anchorWords = anchorWordsVec.toHashSet()
            val anchorCompact = anchorWordsVec.joinToString(" ")

            val urlRaw = "$linkHost $linkPq"
            val urlDecoded = stripDiacriticsAndLower(urlRaw)
            val urlWords = normalizeWords(urlDecoded).toHashSet()
            val urlAlnum = urlDecoded.filter { it.isLetterOrDigit() }

            val pageRaw = "$pageTitle $pageHost $pagePq"
            val pageNorm = stripDiacriticsAndLower(pageRaw)
            val pageWords = normalizeWords(pageNorm).toHashSet()

            val f0 = wordRecall(tWords, anchorWords, anchorNorm)
            val f1 = wordRecall(tWords, urlWords, urlDecoded)

            val tTri = charTrigrams(cleanTitle)
            val aTri = charTrigrams(linkText)
            val f2 = if (tTri.isEmpty()) 0f else tTri.count { it in aTri }.toFloat() / tTri.size.toFloat()

            val f3 = wordRecall(aWords, anchorWords, anchorNorm)
            val f4 = wordRecall(aWords, urlWords, urlDecoded)
            val f5 = wordRecall(aWords, pageWords, pageNorm)

            val f6 = if (tCompact.length >= 2 && anchorCompact.contains(tCompact)) 1f else 0f
            val f7 = if (tSlug.length >= 3 && (urlDecoded.contains(tSlug) || (tNospace.isNotEmpty() && urlAlnum.contains(tNospace)))) 1f else 0f
            val f8 = sameDomainFlag(pageHost, linkHost)
            val f9 = linkDepth.coerceAtMost(8).toFloat() / 8f
            val f10 = linkText.trim().length.coerceAtMost(80).toFloat() / 80f

            val combinedLinkLower = "${linkText.lowercase()} $linkHost${linkPq.lowercase()}"
            val f11 = if (SONG_URL_HINTS.any { combinedLinkLower.contains(it) }) 1f else 0f
            val f12 = if (CONTAINER_HINTS.any { combinedLinkLower.contains(it) }) 1f else 0f
            val f13 = if (NAV_JUNK_HINTS.any { combinedLinkLower.contains(it) }) 1f else 0f

            val targetLower = "$cleanArtist $cleanTitle".lowercase()
            val f14 = if (ALT_VERSION_TERMS.any { t -> combinedLinkLower.contains(t) && !targetLower.contains(t) }) 1f else 0f

            val tScript = dominantLinkScript("$cleanArtist $cleanTitle")
            val f15 = if (tScript == null) {
                0.5f
            } else if (dominantLinkScript(linkText) == tScript) {
                1f
            } else {
                0f
            }

            return byteIds to floatArrayOf(f0, f1, f2, f3, f4, f5, f6, f7, f8, f9, f10, f11, f12, f13, f14, f15)
        }

        private fun stripTitleNoise(title: String): String {
            val out = StringBuilder(title.length)
            var i = 0
            while (i < title.length) {
                val ch = title[i]
                if (ch == '(' || ch == '[') {
                    val close = if (ch == '(') ')' else ']'
                    val endIdx = title.indexOf(close, i + 1)
                    if (endIdx > i) {
                        val innerLow = title.substring(i + 1, endIdx).trim().lowercase()
                        if (NOISE_PREFIXES.any { innerLow.startsWith(it) }) {
                            out.append(' ')
                            i = endIdx + 1
                            continue
                        }
                    }
                }
                out.append(ch)
                i++
            }
            val collapsed = out.toString().trim().split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")
            return collapsed.ifEmpty { title.trim() }
        }

        private fun stripDiacriticsAndLower(s: String): String {
            val out = StringBuilder(s.length)
            for (ch in s.lowercase()) {
                val code = ch.code
                if (code in 0x0591..0x05C7 || code in 0x0300..0x036F) continue
                val mapped = when (ch) {
                    'á', 'à', 'â', 'ä', 'ã', 'å' -> 'a'
                    'é', 'è', 'ê', 'ë' -> 'e'
                    'í', 'ì', 'î', 'ï' -> 'i'
                    'ó', 'ò', 'ô', 'ö', 'õ' -> 'o'
                    'ú', 'ù', 'û', 'ü' -> 'u'
                    'ñ' -> 'n'
                    'ç' -> 'c'
                    else -> ch
                }
                out.append(mapped)
            }
            return out.toString()
        }

        private fun normalizeWords(s: String): List<String> {
            val clean = stripDiacriticsAndLower(s)
            val words = mutableListOf<String>()
            val cur = StringBuilder()
            fun flush() {
                if (cur.isNotEmpty()) {
                    val str = cur.toString()
                    if (str.length >= 2 || (str.length == 1 && str[0].code > 127)) {
                        words += str
                    }
                    cur.setLength(0)
                }
            }
            for (ch in clean) {
                if (ch.isLetterOrDigit()) cur.append(ch) else flush()
            }
            flush()
            return words
        }

        private fun charTrigrams(s: String): Set<String> {
            val compact = normalizeWords(s).joinToString("")
            if (compact.isEmpty()) return emptySet()
            if (compact.length < 3) return setOf(compact)
            val set = HashSet<String>()
            for (i in 0..compact.length - 3) {
                set += compact.substring(i, i + 3)
            }
            return set
        }

        private fun dominantLinkScript(s: String): Int? {
            val counts = IntArray(6)
            for (ch in s) {
                val o = ch.code
                when {
                    o in 0x0590..0x05FF -> counts[0]++
                    o in 0x3040..0x30FF -> counts[1]++
                    o in 0xAC00..0xD7AF -> counts[2]++
                    o in 0x4E00..0x9FFF -> counts[3]++
                    o in 0x0400..0x04FF -> counts[4]++
                    o in 0x0600..0x06FF -> counts[5]++
                }
            }
            var bestIdx = -1
            var bestCount = 0
            for (i in counts.indices) {
                if (counts[i] > bestCount) {
                    bestCount = counts[i]
                    bestIdx = i
                }
            }
            return if (bestCount >= 2) bestIdx else null
        }

        private fun percentDecode(s: String): String {
            val bytes = s.toByteArray(StandardCharsets.UTF_8)
            val out = ByteArray(bytes.size)
            var outLen = 0
            var i = 0
            while (i < bytes.size) {
                if (bytes[i] == '%'.code.toByte() && i + 2 < bytes.size) {
                    val h = hexVal(bytes[i + 1])
                    val l = hexVal(bytes[i + 2])
                    if (h >= 0 && l >= 0) {
                        out[outLen++] = ((h shl 4) or l).toByte()
                        i += 3
                        continue
                    }
                }
                out[outLen++] = bytes[i]
                i++
            }
            return String(out, 0, outLen, StandardCharsets.UTF_8)
        }

        private fun hexVal(b: Byte): Int =
            when (b.toInt()) {
                in '0'.code..'9'.code -> b.toInt() - '0'.code
                in 'a'.code..'f'.code -> b.toInt() - 'a'.code + 10
                in 'A'.code..'F'.code -> b.toInt() - 'A'.code + 10
                else -> -1
            }

        private fun urlHostAndPath(url: String): Triple<String, String, Int> {
            val trimmed = url.trim()
            val schemeIdx = trimmed.indexOf("://")
            val afterScheme = if (schemeIdx >= 0) trimmed.substring(schemeIdx + 3) else trimmed
            val slashIdx = afterScheme.indexOf('/')
            val hostPort = if (slashIdx >= 0) afterScheme.substring(0, slashIdx) else afterScheme
            val rest = if (slashIdx >= 0) afterScheme.substring(slashIdx) else ""
            val host = hostPort.substringBefore(':').lowercase().removePrefix("www.")
            val pathOnly = rest.substringBefore('?').substringBefore('#')
            val depth = pathOnly.split('/').count { it.isNotEmpty() }
            val pq = percentDecode(rest.substringBefore('#'))
            return Triple(host, pq, depth)
        }

        private fun sameDomainFlag(pageHost: String, linkHost: String): Float {
            if (pageHost.isEmpty() || linkHost.isEmpty()) return 0f
            if (pageHost == linkHost) return 1f
            if (pageHost.endsWith(".$linkHost") || linkHost.endsWith(".$pageHost")) return 1f
            val pParts = pageHost.split('.')
            val lParts = linkHost.split('.')
            if (pParts.size >= 2 && lParts.size >= 2 &&
                pParts[pParts.size - 2] == lParts[lParts.size - 2] &&
                pParts[pParts.size - 1] == lParts[lParts.size - 1]
            ) {
                return 1f
            }
            return 0f
        }

        private fun wordRecall(targetWords: List<String>, hayWords: Set<String>, hayStr: String): Float {
            if (targetWords.isEmpty()) return 0f
            val hits = targetWords.count { w -> w in hayWords || (w.length >= 3 && hayStr.contains(w)) }
            return hits.toFloat() / targetWords.size.toFloat()
        }
    }
}
