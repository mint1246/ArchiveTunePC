/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.lyrics

import kotlin.math.abs

enum class LyricsMatchQuality {
    HIGH,
    MEDIUM,
    LOW,
}

data class LyricsQualityAssessment(
    val quality: LyricsMatchQuality,
    val reason: String,
)

/**
 * Deterministic quality gate for standard lyrics providers.
 *
 * Designed to catch false matches such as an unreleased track ("Can U Be") being mapped to an
 * unrelated song ("Never See Me Again") or a non-English track (Hebrew, Japanese, etc.) returning
 * unrelated English lyrics — so ArchiveTune only invokes the AI web extractor when standard
 * providers either return nothing or return low-confidence/mismatched results.
 */
object LyricsResultQualityScorer {
    private val LRC_TAG_REGEX = Regex("""^\s*\[(ti|ar|al|length)\s*:\s*([^\]]+)\]\s*$""", RegexOption.IGNORE_CASE)
    private val LRC_TIME_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val TTML_BEGIN_REGEX = Regex("""begin\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val TTML_PARAGRAPH_REGEX = Regex("""<p\b[^>]*>(.*?)</p>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val XML_TAG_REGEX = Regex("""<[^>]+>""")
    private val FEATURE_SUFFIX = Regex("""[\[(](?:feat(?:uring)?|ft|prod|official|lyrics?|audio|video|remaster|version|ver\.|live|demo|unreleased)[^\])]*[\])]""", RegexOption.IGNORE_CASE)
    private val NON_WORD_REGEX = Regex("""[^\p{L}\p{N}]+""")
    private val PLACEHOLDER_LINE_REGEX = Regex(
        """^(?:instrumental|music|♪+|♫+|\.\.\.|lyrics?\s+(?:not\s+available|unavailable|coming\s+soon)|we\s+do\s+not\s+have\s+the\s+lyrics).*$""",
        RegexOption.IGNORE_CASE,
    )
    private val YT_AUTO_CAPTION_LINE_REGEX = Regex(
        """^\s*\[(?:music|applause|laughter|cheering|singing|__+)\]\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val STOP_WORDS = setOf(
        "the", "a", "an", "of", "in", "on", "to", "for", "and", "or", "is", "it", "my", "me", "you", "your",
        "feat", "ft", "remix", "edit", "version", "live", "demo", "intro", "outro", "interlude",
    )

    fun assess(request: LyricsRequest, document: LyricsDocument): LyricsQualityAssessment {
        val raw = document.text.trim()
        if (raw.isEmpty()) {
            return LyricsQualityAssessment(LyricsMatchQuality.LOW, "Empty lyrics payload")
        }

        // 1. Check embedded LRC metadata tags ([ti:...], [ar:...]) for outright wrong-song matches.
        val tags = extractLrcTags(raw)
        val tagTitle = tags["ti"]
        if (!tagTitle.isNullOrBlank() && !titlesCompatible(request.title, tagTitle)) {
            return LyricsQualityAssessment(
                LyricsMatchQuality.LOW,
                "Embedded LRC title '$tagTitle' does not match '${request.title}'",
            )
        }
        val tagArtist = tags["ar"]
        if (!tagArtist.isNullOrBlank() && !artistsCompatible(request.artist, tagArtist)) {
            return LyricsQualityAssessment(
                LyricsMatchQuality.LOW,
                "Embedded LRC artist '$tagArtist' does not match '${request.artist}'",
            )
        }

        // 2. Extract clean lyric lines (without timestamps/tags).
        val contentLines = extractContentLines(raw, document.format)
        if (contentLines.size < 4) {
            return LyricsQualityAssessment(LyricsMatchQuality.LOW, "Too few lyric lines (${contentLines.size})")
        }
        val nonPlaceholder = contentLines.count { !PLACEHOLDER_LINE_REGEX.matches(it) }
        if (nonPlaceholder < 4 || nonPlaceholder * 2 < contentLines.size) {
            return LyricsQualityAssessment(LyricsMatchQuality.LOW, "Mostly placeholder or instrumental lines")
        }
        val autoCaptionTags = contentLines.count { YT_AUTO_CAPTION_LINE_REGEX.matches(it) }
        if (autoCaptionTags >= 2 || (autoCaptionTags >= 1 && contentLines.any { it.contains("[__]") })) {
            return LyricsQualityAssessment(
                LyricsMatchQuality.LOW,
                "Lyrics appear to be YouTube auto-generated captions ($autoCaptionTags caption tags)",
            )
        }
        val joinedContent = contentLines.joinToString("\n")
        if (joinedContent.length < 60) {
            return LyricsQualityAssessment(LyricsMatchQuality.LOW, "Lyrics text too short (${joinedContent.length} chars)")
        }

        // 3. Non-Latin script consistency: if the requested title is clearly written in Hebrew,
        //    Japanese, Korean, Cyrillic, Arabic, or Thai, completely Latin-only lyrics strongly
        //    indicate either a wrong song or a missing original-script track.
        val titleScript = dominantNonLatinScript(request.title)
        if (titleScript != null) {
            val matchingChars = countScriptChars(joinedContent, titleScript)
            if (matchingChars < 6) {
                return LyricsQualityAssessment(
                    LyricsMatchQuality.LOW,
                    "Script mismatch: title uses $titleScript but lyrics have almost no $titleScript characters",
                )
            }
        }

        // 4. Synced timeline vs known track duration check (catches e.g. 3:30 track -> 9:00 song).
        if (document.synchronized && request.durationSeconds > 0) {
            val maxTimestampSec = extractMaxTimestampSeconds(raw, document.format)
            if (maxTimestampSec != null) {
                val trackSec = request.durationSeconds
                val overshoot = maxTimestampSec - trackSec
                if (overshoot > maxOf(25, (trackSec * 0.22).toInt())) {
                    return LyricsQualityAssessment(
                        LyricsMatchQuality.LOW,
                        "Synced lyrics run to ${maxTimestampSec}s for a ${trackSec}s track",
                    )
                }
                if (trackSec >= 75 && maxTimestampSec < (trackSec * 0.28).toInt()) {
                    return LyricsQualityAssessment(
                        LyricsMatchQuality.LOW,
                        "Synced lyrics stop at ${maxTimestampSec}s for a ${trackSec}s track",
                    )
                }
            }
        }

        // 5. Line density sanity against known track duration (plain or synced).
        if (request.durationSeconds >= 90 && contentLines.size > request.durationSeconds * 2) {
            return LyricsQualityAssessment(
                LyricsMatchQuality.LOW,
                "Abnormally high line count (${contentLines.size}) for ${request.durationSeconds}s track",
            )
        }

        // 6. High vs Medium classification:
        //    Synced lyrics passing all checks -> HIGH; clean plain lyrics -> MEDIUM.
        return if (document.synchronized) {
            LyricsQualityAssessment(LyricsMatchQuality.HIGH, "Synced lyrics passed duration, tag, and script checks")
        } else {
            LyricsQualityAssessment(LyricsMatchQuality.MEDIUM, "Plain lyrics passed tag, length, and script checks")
        }
    }

    internal fun titlesCompatible(requestedTitle: String, candidateTitle: String): Boolean {
        val reqTokens = significantTokens(requestedTitle)
        val candTokens = significantTokens(candidateTitle)
        if (reqTokens.isEmpty() || candTokens.isEmpty()) return true
        // If scripts differ (e.g., romanized vs native), don't falsely reject here.
        if (dominantNonLatinScript(requestedTitle) != dominantNonLatinScript(candidateTitle)) return true
        val overlap = reqTokens.intersect(candTokens).size
        if (overlap == 0) {
            // Also check substring containment for compound words / CJK without spaces.
            val rCompact = normalizeCompact(requestedTitle)
            val cCompact = normalizeCompact(candidateTitle)
            if (rCompact.length >= 3 && cCompact.length >= 3 && (rCompact in cCompact || cCompact in rCompact)) {
                return true
            }
            return false
        }
        val ratio = overlap.toDouble() / minOf(reqTokens.size, candTokens.size).toDouble()
        return ratio >= 0.4
    }

    internal fun artistsCompatible(requestedArtist: String, candidateArtist: String): Boolean {
        val reqTokens = significantTokens(requestedArtist)
        val candTokens = significantTokens(candidateArtist)
        if (reqTokens.isEmpty() || candTokens.isEmpty()) return true
        if (dominantNonLatinScript(requestedArtist) != dominantNonLatinScript(candidateArtist)) return true
        if (reqTokens.intersect(candTokens).isNotEmpty()) return true
        val rCompact = normalizeCompact(requestedArtist)
        val cCompact = normalizeCompact(candidateArtist)
        return rCompact.length >= 3 && cCompact.length >= 3 && (rCompact in cCompact || cCompact in rCompact)
    }

    private fun significantTokens(text: String): Set<String> {
        val cleaned = text.replace(FEATURE_SUFFIX, " ").lowercase()
        val rawTokens = NON_WORD_REGEX.split(cleaned).filter { it.length >= 2 }
        val filtered = rawTokens.filterNot { it in STOP_WORDS }.toSet()
        return filtered.ifEmpty { rawTokens.toSet() }
    }

    private fun normalizeCompact(text: String): String =
        NON_WORD_REGEX.replace(text.replace(FEATURE_SUFFIX, ""), "").lowercase()

    private fun extractLrcTags(text: String): Map<String, String> =
        buildMap {
            for (line in text.lineSequence().take(25)) {
                val m = LRC_TAG_REGEX.matchEntire(line) ?: continue
                put(m.groupValues[1].lowercase(), m.groupValues[2].trim())
            }
        }

    private fun extractContentLines(raw: String, format: LyricsFormat): List<String> {
        if (format == LyricsFormat.TTML) {
            val paragraphs = TTML_PARAGRAPH_REGEX.findAll(raw).map { match ->
                XML_TAG_REGEX.replace(match.groupValues[1], " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            }.filter { it.length >= 2 }.toList()
            if (paragraphs.isNotEmpty()) return paragraphs
        }
        if (format == LyricsFormat.TTML || format == LyricsFormat.QRC) {
            val stripped = XML_TAG_REGEX.replace(raw, "\n")
            return stripped.lineSequence().map(String::trim).filter { it.length >= 2 }.toList()
        }
        return raw.lineSequence()
            .filterNot { LRC_TAG_REGEX.matches(it) }
            .map { LRC_TIME_REGEX.replace(it, "").trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    private fun extractMaxTimestampSeconds(raw: String, format: LyricsFormat): Int? {
        if (format == LyricsFormat.TTML) {
            var maxSec = -1
            for (m in TTML_BEGIN_REGEX.findAll(raw)) {
                val sec = parseTtmlTimeSeconds(m.groupValues[1]) ?: continue
                if (sec > maxSec) maxSec = sec
            }
            return maxSec.takeIf { it >= 0 }
        }
        var maxSec = -1
        for (m in LRC_TIME_REGEX.findAll(raw)) {
            val min = m.groupValues[1].toIntOrNull() ?: continue
            val sec = m.groupValues[2].toIntOrNull() ?: continue
            val total = min * 60 + sec
            if (total > maxSec) maxSec = total
        }
        return maxSec.takeIf { it >= 0 }
    }

    private fun parseTtmlTimeSeconds(value: String): Int? {
        val v = value.trim()
        if (v.endsWith("ms", ignoreCase = true)) {
            return v.dropLast(2).toDoubleOrNull()?.div(1000.0)?.toInt()
        }
        if (v.endsWith("s", ignoreCase = true)) {
            return v.dropLast(1).toDoubleOrNull()?.toInt()
        }
        val parts = v.split(':')
        return when (parts.size) {
            2 -> {
                val m = parts[0].toIntOrNull() ?: return null
                val s = parts[1].toDoubleOrNull()?.toInt() ?: return null
                m * 60 + s
            }
            3 -> {
                val h = parts[0].toIntOrNull() ?: return null
                val m = parts[1].toIntOrNull() ?: return null
                val s = parts[2].toDoubleOrNull()?.toInt() ?: return null
                h * 3600 + m * 60 + s
            }
            else -> v.toDoubleOrNull()?.toInt()
        }
    }

    internal enum class NonLatinScript {
        HEBREW,
        JAPANESE,
        KOREAN,
        CYRILLIC,
        ARABIC,
        THAI,
        CJK,
    }

    internal fun dominantNonLatinScript(text: String): NonLatinScript? {
        val counts = NonLatinScript.entries.associateWith { countScriptChars(text, it) }
        val (best, count) = counts.maxByOrNull { it.value } ?: return null
        if (count < 2) return null
        // Japanese titles frequently mix Kana + Kanji; prefer JAPANESE when Kana is present.
        if (best == NonLatinScript.CJK && (counts[NonLatinScript.JAPANESE] ?: 0) >= 1) {
            return NonLatinScript.JAPANESE
        }
        return best
    }

    internal fun countScriptChars(text: String, script: NonLatinScript): Int {
        var n = 0
        for (ch in text) {
            val match = when (script) {
                NonLatinScript.HEBREW -> ch in '\u0590'..'\u05FF'
                NonLatinScript.JAPANESE -> ch in '\u3040'..'\u30FF'
                NonLatinScript.KOREAN -> ch in '\uAC00'..'\uD7AF'
                NonLatinScript.CYRILLIC -> ch in '\u0400'..'\u04FF'
                NonLatinScript.ARABIC -> ch in '\u0600'..'\u06FF'
                NonLatinScript.THAI -> ch in '\u0E00'..'\u0E7F'
                NonLatinScript.CJK -> ch in '\u4E00'..'\u9FFF'
            }
            if (match) n++
        }
        return n
    }
}
