/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

private val artworkPathSize = Regex("w\\d+-h\\d+")
private val artworkParamSize = Regex("=w(\\d+)-h(\\d+)")
private val artworkSquareSize = Regex("=s(\\d+)")
private val artworkDuplicateSize = Regex("-s\\d+")
private val artworkQualityParam = Regex("-l\\d+")

/** Resize Google/YouTube Music artwork URLs to a target square size, preserving non-Google hosts verbatim. */
internal fun String.androidSizedArtwork(targetPx: Int, quality: Int? = null): String {
    val px = targetPx.coerceIn(32, 2048)
    val host = substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase()
    if (!(host == "googleusercontent.com" || host.endsWith(".googleusercontent.com") ||
            host == "ggpht.com" || host.endsWith(".ggpht.com"))) return this
    val q = quality?.coerceIn(30, 100)
    if (artworkPathSize.containsMatchIn(this)) {
        val resized = replace(artworkPathSize, "w$px-h$px")
        return if (q != null) {
            when {
                artworkQualityParam.containsMatchIn(resized) -> resized.replace(artworkQualityParam, "-l$q")
                '=' in resized -> "$resized-l$q-rj"
                else -> resized
            }
        } else {
            resized
        }
    }
    if (artworkParamSize.containsMatchIn(this)) return "${split("=w")[0]}=w$px-h$px-p-l${q ?: 90}-rj"
    artworkSquareSize.find(this)?.let { match ->
        val base = substring(0, match.range.first) + "=s$px" + substring(match.range.last + 1).replace(artworkDuplicateSize, "")
        return if (q != null && artworkQualityParam.containsMatchIn(base)) base.replace(artworkQualityParam, "-l$q") else base
    }
    return this
}

/** YouTubeUtils.highRes: preserve source/crop family, including all ytimg variants. */
internal fun String.androidHighResArtwork(): String = androidSizedArtwork(1080)
