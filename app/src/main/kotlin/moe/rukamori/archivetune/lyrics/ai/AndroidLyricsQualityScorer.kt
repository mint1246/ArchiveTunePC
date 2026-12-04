/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

object AndroidLyricsQualityScorer {
    private val FEATURE_SUFFIX = Regex(
        """[\[(](?:feat(?:uring)?|ft|prod|official|lyrics?|audio|video|remaster|version|ver\.|live|demo|unreleased)[^\])]*[\])]""",
        RegexOption.IGNORE_CASE,
    )
    private val NON_WORD_REGEX = Regex("""[^\p{L}\p{N}]+""")
    private val STOP_WORDS = setOf(
        "the", "a", "an", "of", "in", "on", "to", "for", "and", "or", "is", "it", "my", "me", "you", "your",
        "feat", "ft", "remix", "edit", "version", "live", "demo", "intro", "outro", "interlude",
    )

    enum class NonLatinScript {
        HEBREW,
        JAPANESE,
        KOREAN,
        CYRILLIC,
        ARABIC,
        THAI,
        CJK,
    }

    fun titlesCompatible(requestedTitle: String, candidateTitle: String): Boolean {
        val reqTokens = significantTokens(requestedTitle)
        val candTokens = significantTokens(candidateTitle)
        if (reqTokens.isEmpty() || candTokens.isEmpty()) return true
        if (dominantNonLatinScript(requestedTitle) != dominantNonLatinScript(candidateTitle)) return true
        val overlap = reqTokens.intersect(candTokens).size
        if (overlap == 0) {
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

    fun artistsCompatible(requestedArtist: String, candidateArtist: String): Boolean {
        val reqTokens = significantTokens(requestedArtist)
        val candTokens = significantTokens(candidateArtist)
        if (reqTokens.isEmpty() || candTokens.isEmpty()) return true
        if (dominantNonLatinScript(requestedArtist) != dominantNonLatinScript(candidateArtist)) return true
        if (reqTokens.intersect(candTokens).isNotEmpty()) return true
        val rCompact = normalizeCompact(requestedArtist)
        val cCompact = normalizeCompact(candidateArtist)
        return rCompact.length >= 3 && cCompact.length >= 3 && (rCompact in cCompact || cCompact in rCompact)
    }

    fun dominantNonLatinScript(text: String): NonLatinScript? {
        val counts = NonLatinScript.entries.associateWith { countScriptChars(text, it) }
        val (best, count) = counts.maxByOrNull { it.value } ?: return null
        if (count < 2) return null
        if (best == NonLatinScript.CJK && (counts[NonLatinScript.JAPANESE] ?: 0) >= 1) {
            return NonLatinScript.JAPANESE
        }
        return best
    }

    fun countScriptChars(text: String, script: NonLatinScript): Int {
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

    private fun significantTokens(text: String): Set<String> {
        val cleaned = text.replace(FEATURE_SUFFIX, " ").lowercase()
        val rawTokens = NON_WORD_REGEX.split(cleaned).filter { it.length >= 2 }
        val filtered = rawTokens.filterNot { it in STOP_WORDS }.toSet()
        return filtered.ifEmpty { rawTokens.toSet() }
    }

    private fun normalizeCompact(text: String): String =
        NON_WORD_REGEX.replace(text.replace(FEATURE_SUFFIX, ""), "").lowercase()
}
