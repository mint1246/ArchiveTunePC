/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.rukamori.archivetune.curlimpersonate.BrowserProfile
import moe.rukamori.archivetune.curlimpersonate.CurlImpersonateClient
import moe.rukamori.archivetune.curlimpersonate.CurlImpersonateRequest
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class WebSearchHit(
    val title: String,
    val url: String,
    val host: String,
    /** True for search-result or artist/album hub pages intended for Mini-Jev 1-hop navigation. */
    val isHubPage: Boolean = false,
    /** Priority boost from direct structured search APIs (Genius, Bandcamp, Letras, Musixmatch). */
    val sourcePriority: Int = 0,
)

/**
 * Lightweight, keyless DuckDuckGo HTML search + page fetcher backed by `:curl-impersonate`.
 * Uses script-aware localized lyrics keywords (Hebrew `מילים לשיר`, Japanese `歌詞`, Korean `가사`,
 * etc.) so niche non-English songs hit native-language lyrics pages instead of English-only results.
 */
open class DuckDuckGoLyricsSearchClient(
    private val clientProvider: () -> CurlImpersonateClient,
    private val impersonateProfile: String = BrowserProfile.CHROME_136,
) {
    open suspend fun search(request: LyricsRequest, maxResults: Int = 8): List<WebSearchHit> =
        coroutineScope {
            val cleanedRawTitle = cleanSearchTitle(request.title)
            val (effectiveArtist, effectiveTitle) = splitEmbeddedArtistTitle(request.artist, cleanedRawTitle)
            val queryCore = buildQueryCore(effectiveArtist, effectiveTitle)
            val script = LyricsResultQualityScorer.dominantNonLatinScript(queryCore)

            // Fire DuckDuckGo + relevant direct structured sources in parallel via Chrome 136 TLS.
            // Skip Latin-only Letras API for non-Latin scripts (Hebrew, Japanese, Korean, etc.) to save latency.
            val ddgDeferred = async { runCatching { searchDuckDuckGo(request, maxResults) }.getOrDefault(emptyList()) }
            val geniusDeferred = async { runCatching { searchGeniusApi(queryCore, effectiveArtist, effectiveTitle) }.getOrDefault(emptyList()) }
            val bandcampDeferred = async { runCatching { searchBandcampApi(effectiveArtist, effectiveTitle) }.getOrDefault(emptyList()) }
            val letrasDeferred = if (script == null) {
                async { runCatching { searchLetrasApi(queryCore, effectiveArtist, effectiveTitle) }.getOrDefault(emptyList()) }
            } else {
                null
            }
            val mxmDirect = buildMusixmatchDirectHit(effectiveArtist, effectiveTitle)
            val hebrewHubs = if (script == LyricsResultQualityScorer.NonLatinScript.HEBREW) {
                buildHebrewDirectSearchHubs(effectiveArtist, effectiveTitle)
            } else {
                emptyList()
            }

            val allHits = buildList {
                addAll(geniusDeferred.await())
                addAll(ddgDeferred.await())
                addAll(bandcampDeferred.await())
                if (letrasDeferred != null) addAll(letrasDeferred.await())
                mxmDirect?.let(::add)
                addAll(hebrewHubs)
            }
            val seen = HashSet<String>()
            val deduped = allHits.filter { hit ->
                val key = hit.url.substringBefore('#').trimEnd('/')
                seen.add(key)
            }
            rankSearchHits(deduped, artist = effectiveArtist, title = effectiveTitle).take(maxResults.coerceAtLeast(8))
        }

    private suspend fun searchDuckDuckGo(request: LyricsRequest, maxResults: Int): List<WebSearchHit> {
        val cleanedRawTitle = cleanSearchTitle(request.title)
        val (effectiveArtist, effectiveTitle) = splitEmbeddedArtistTitle(request.artist, cleanedRawTitle)
        val query = buildLocalizedQuery(request.artist, request.title)
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8)
        val url = "https://html.duckduckgo.com/html/?q=$encoded"
        val body = executeGetText(url, connectTimeoutMs = 4_000, timeoutMs = 6_500) ?: return emptyList()
        return parseDdgHtmlResults(body, maxResults, artist = effectiveArtist, title = effectiveTitle)
    }

    private suspend fun searchGeniusApi(queryCore: String, artist: String, title: String): List<WebSearchHit> {
        if (queryCore.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(queryCore, StandardCharsets.UTF_8)
        val body = executeGetText(
            "https://genius.com/api/search/multi?q=$encoded",
            connectTimeoutMs = 3_500,
            timeoutMs = 5_000,
        ) ?: return emptyList()
        return parseGeniusMultiSearchJson(body, artist = artist, title = title)
    }

    private suspend fun searchBandcampApi(artist: String, title: String): List<WebSearchHit> =
        coroutineScope {
            val queries = listOfNotNull(
                title.takeIf { it.length >= 2 },
                artist.takeIf { it.length >= 2 && !it.equals(title, ignoreCase = true) },
            ).distinct()
            queries.map { q ->
                async {
                    val encoded = URLEncoder.encode(q, StandardCharsets.UTF_8)
                    val body = executeGetText(
                        "https://bandcamp.com/api/fuzzysearch/2/app_autocomplete?q=$encoded&param_with_locations=true",
                        connectTimeoutMs = 3_500,
                        timeoutMs = 5_000,
                    ) ?: return@async emptyList()
                    parseBandcampAutocompleteJson(body, artist = artist, title = title)
                }
            }.awaitAll().flatten()
        }

    private suspend fun searchLetrasApi(queryCore: String, artist: String, title: String): List<WebSearchHit> {
        if (queryCore.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(queryCore, StandardCharsets.UTF_8)
        val body = executeGetText(
            "https://solr.sscdn.co/letras/m1/?q=$encoded&wt=json",
            connectTimeoutMs = 3_500,
            timeoutMs = 5_000,
        ) ?: return emptyList()
        return parseLetrasSolrJson(body, artist = artist, title = title)
    }

    private suspend fun executeGetText(
        url: String,
        connectTimeoutMs: Int = 8_000,
        timeoutMs: Int = 12_000,
    ): String? {
        currentCoroutineContext().ensureActive()
        return try {
            val response = clientProvider().executeAsync(
                CurlImpersonateRequest(
                    url = url,
                    method = "GET",
                    impersonate = impersonateProfile,
                    defaultHeaders = true,
                    connectTimeoutMs = connectTimeoutMs,
                    timeoutMs = timeoutMs,
                    maxResponseBytes = 2 * 1024 * 1024,
                ),
            )
            currentCoroutineContext().ensureActive()
            if (!response.isSuccessful) null else response.bodyAsText()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    open suspend fun fetchHtml(url: String): Pair<String, String>? {
        currentCoroutineContext().ensureActive()
        return try {
            val isSlowOrigin = url.contains(".bandcamp.com", ignoreCase = true)
            val response = clientProvider().executeAsync(
                CurlImpersonateRequest(
                    url = url,
                    method = "GET",
                    impersonate = impersonateProfile,
                    defaultHeaders = true,
                    connectTimeoutMs = if (isSlowOrigin) 6_000 else 4_500,
                    timeoutMs = if (isSlowOrigin) 16_000 else 8_000,
                    maxResponseBytes = 2 * 1024 * 1024,
                ),
            )
            currentCoroutineContext().ensureActive()
            if (!response.isSuccessful) return null
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.isNotEmpty() && !contentType.contains("html") && !contentType.contains("text")) {
                return null
            }
            val text = response.bodyAsText()
            if (text.length < 300 || isBotInterstitial(text)) return null
            response.finalUrl.ifBlank { url } to text
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private val SKIP_HOSTS = setOf(
            "youtube.com",
            "youtu.be",
            "music.youtube.com",
            "open.spotify.com",
            "spotify.com",
            "music.apple.com",
            "shazam.com",
            "instagram.com",
            "facebook.com",
            "tiktok.com",
            "x.com",
            "twitter.com",
            "amazon.com",
            "soundcloud.com",
        )

        internal val PREFERRED_LYRICS_HOST_HINTS = listOf(
            "genius.com",
            "shironet.mako.co.il",
            "tab4u.com",
            "songish.co",
            "matchlyric.com",
            "plyric.com",
            "bandcamp.com",
            "lyricstranslate.com",
            "vocaloidlyrics.miraheze.org",
            "j-lyric.net",
            "uta-net.com",
            "utaten.com",
            "letras.mus.br",
            "azlyrics.com",
            "wikisource.org",
            "fandom.com",
            "miraheze.org",
            "blogspot.com",
            "wordpress.com",
            "tumblr.com",
            "reddit.com",
        )

        private val TITLE_NOISE_PAREN = Regex(
            """[\[(](?:official|lyrics?|audio|video|hd|hq|4k|best\s+version|full\s+version|unreleased|leaked|leak|remaster(?:ed)?|clean|explicit|slowed|reverb|sped\s+up|nightcore|edit|v\d+)[^\])]*[\])]""",
            RegexOption.IGNORE_CASE,
        )

        fun cleanSearchTitle(title: String): String =
            title
                .replace(TITLE_NOISE_PAREN, " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        /**
         * Splits YouTube-style packed titles such as `"שחר הלל ושירו - לבד במדבר"` into
         * `(effectiveArtist = "שחר הלל ושירו", effectiveTitle = "לבד במדבר")`.
         * Falls back to `(artist.trim(), cleanedTitle)` when no separator is present.
         */
        fun splitEmbeddedArtistTitle(artist: String, cleanedTitle: String): Pair<String, String> {
            val cleanedArtist = artist.trim()
            val dashIdx = cleanedTitle.indexOf(" - ")
            if (dashIdx >= 2 && dashIdx < cleanedTitle.length - 4) {
                val left = cleanedTitle.substring(0, dashIdx).trim()
                val right = cleanedTitle.substring(dashIdx + 3).trim()
                if (left.length >= 2 && right.length >= 2) {
                    return left to right
                }
            }
            return cleanedArtist to cleanedTitle
        }

        fun buildQueryCore(artist: String, cleanedTitle: String): String {
            val (effectiveArtist, effectiveTitle) = splitEmbeddedArtistTitle(artist, cleanedTitle)
            return "$effectiveArtist $effectiveTitle".replace(Regex("\\s+"), " ").trim()
        }

        fun buildLocalizedQuery(artist: String, title: String): String {
            val cleanedTitle = cleanSearchTitle(title)
            val queryCore = buildQueryCore(artist, cleanedTitle)
            val keyword = when (LyricsResultQualityScorer.dominantNonLatinScript(queryCore)) {
                LyricsResultQualityScorer.NonLatinScript.HEBREW -> "מילים לשיר"
                LyricsResultQualityScorer.NonLatinScript.JAPANESE -> "歌詞"
                LyricsResultQualityScorer.NonLatinScript.KOREAN -> "가사"
                LyricsResultQualityScorer.NonLatinScript.CJK -> "歌词"
                LyricsResultQualityScorer.NonLatinScript.CYRILLIC -> "текст песни"
                LyricsResultQualityScorer.NonLatinScript.ARABIC -> "كلمات"
                LyricsResultQualityScorer.NonLatinScript.THAI -> "เนื้อเพลง"
                null -> "lyrics"
            }
            return "$queryCore $keyword".trim()
        }

        internal fun sanitizeBandcampUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            // Bandcamp fuzzysearch occasionally doubles the origin: "https://x.bandcamp.comhttps://x.bandcamp.com/album/y"
            val lastHttp = trimmed.lastIndexOf("https://")
            val fixed = if (lastHttp > 0) trimmed.substring(lastHttp) else trimmed
            return fixed.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }

        internal fun parseGeniusMultiSearchJson(
            rawJson: String,
            artist: String = "",
            title: String = "",
        ): List<WebSearchHit> {
            val out = mutableListOf<WebSearchHit>()
            val sections = runCatching { JSONObject(rawJson).optJSONObject("response")?.optJSONArray("sections") }
                .getOrNull() ?: return emptyList()
            for (sIdx in 0 until sections.length()) {
                val sec = sections.optJSONObject(sIdx) ?: continue
                val hits = sec.optJSONArray("hits") ?: continue
                for (hIdx in 0 until hits.length()) {
                    val hit = hits.optJSONObject(hIdx) ?: continue
                    val type = hit.optString("type").lowercase()
                    val res = hit.optJSONObject("result") ?: continue
                    val url = res.optString("url").trim()
                    if (!url.startsWith("https://genius.com/")) continue
                    when (type) {
                        "song" -> {
                            val fullTitle = res.optString("full_title")
                                .ifBlank { "${res.optString("artist_names")} - ${res.optString("title")}" }
                                .trim()
                            out += WebSearchHit(
                                title = fullTitle,
                                url = url,
                                host = "genius.com",
                                isHubPage = false,
                                sourcePriority = 3,
                            )
                        }
                        "artist", "album" -> {
                            val name = res.optString("name").ifBlank { res.optString("full_title") }.trim()
                            if (name.isNotEmpty() && (artist.isBlank() || LyricsResultQualityScorer.titlesCompatible(artist, name))) {
                                out += WebSearchHit(
                                    title = name,
                                    url = url,
                                    host = "genius.com",
                                    isHubPage = true,
                                    sourcePriority = 1,
                                )
                            }
                        }
                    }
                    if (out.size >= 4) break
                }
            }
            return out
        }

        internal fun parseBandcampAutocompleteJson(
            rawJson: String,
            artist: String = "",
            title: String = "",
        ): List<WebSearchHit> {
            val results = runCatching { JSONObject(rawJson).optJSONArray("results") }.getOrNull() ?: return emptyList()
            val out = mutableListOf<WebSearchHit>()
            for (i in 0 until results.length()) {
                val obj = results.optJSONObject(i) ?: continue
                val type = obj.optString("type").lowercase() // t=track, a=album, b=band
                val url = sanitizeBandcampUrl(obj.optString("url")) ?: continue
                val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("").lowercase().removePrefix("www.")
                if (host.isEmpty()) continue
                val name = obj.optString("name").trim()
                val bandName = obj.optString("band_name").trim()
                val displayTitle = if (bandName.isNotEmpty() && !name.contains(bandName, ignoreCase = true)) {
                    "$bandName - $name"
                } else {
                    name
                }
                when (type) {
                    "t" -> {
                        val titleOk = title.isBlank() || LyricsResultQualityScorer.titlesCompatible(title, name)
                        val sameScriptArtistMismatch = artist.isNotBlank() && bandName.isNotBlank() &&
                            LyricsResultQualityScorer.dominantNonLatinScript(artist) ==
                            LyricsResultQualityScorer.dominantNonLatinScript(bandName) &&
                            !LyricsResultQualityScorer.artistsCompatible(artist, bandName)
                        if (titleOk && !sameScriptArtistMismatch) {
                            val artistMatches = artist.isNotBlank() && bandName.isNotBlank() &&
                                LyricsResultQualityScorer.artistsCompatible(artist, bandName)
                            out += WebSearchHit(
                                title = displayTitle,
                                url = url,
                                host = host,
                                isHubPage = false,
                                sourcePriority = if (artistMatches) 2 else 1,
                            )
                        }
                    }
                    "a", "b" -> {
                        val matchesArtist = artist.isNotBlank() &&
                            (LyricsResultQualityScorer.titlesCompatible(artist, name) ||
                                LyricsResultQualityScorer.titlesCompatible(artist, bandName))
                        val matchesTitle = title.isNotBlank() && LyricsResultQualityScorer.titlesCompatible(title, name)
                        if (matchesArtist || matchesTitle) {
                            out += WebSearchHit(
                                title = displayTitle,
                                url = url,
                                host = host,
                                isHubPage = true,
                                sourcePriority = if (type == "a") 2 else 1,
                            )
                        }
                    }
                }
                if (out.size >= 4) break
            }
            return out
        }

        internal fun parseLetrasSolrJson(
            rawJson: String,
            artist: String = "",
            title: String = "",
        ): List<WebSearchHit> {
            // Letras wraps JSON in JSONP: `LetrasSug({...})`
            val start = rawJson.indexOf('{')
            val end = rawJson.lastIndexOf('}')
            if (start < 0 || end <= start) return emptyList()
            val docs = runCatching {
                JSONObject(rawJson.substring(start, end + 1))
                    .optJSONObject("response")
                    ?.optJSONArray("docs")
            }.getOrNull() ?: return emptyList()
            val out = mutableListOf<WebSearchHit>()
            for (i in 0 until docs.length()) {
                val d = docs.optJSONObject(i) ?: continue
                val dns = d.optString("dns").trim()
                val urlSlug = d.optString("url").trim()
                val art = d.optString("art").trim()
                val txt = d.optString("txt").trim()
                if (dns.isEmpty() || urlSlug.isEmpty() || txt.isEmpty()) continue
                if (title.isNotBlank() && !LyricsResultQualityScorer.titlesCompatible(title, txt)) continue
                if (artist.isNotBlank() && !LyricsResultQualityScorer.titlesCompatible(artist, art)) continue
                out += WebSearchHit(
                    title = "$art - $txt",
                    url = "https://www.letras.mus.br/$dns/$urlSlug/",
                    host = "letras.mus.br",
                    isHubPage = false,
                    sourcePriority = 2,
                )
                if (out.size >= 2) break
            }
            return out
        }

        internal fun buildMusixmatchDirectHit(artist: String, title: String): WebSearchHit? {
            if (artist.isBlank() || title.isBlank()) return null
            val aSlug = artist.trim().replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')
            val tSlug = title.trim().replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')
            if (aSlug.length < 2 || tSlug.length < 2) return null
            return WebSearchHit(
                title = "$artist - $title lyrics | Musixmatch",
                url = "https://www.musixmatch.com/lyrics/$aSlug/$tSlug",
                host = "musixmatch.com",
                isHubPage = false,
                sourcePriority = 1,
            )
        }

        internal fun buildHebrewDirectSearchHubs(artist: String, title: String): List<WebSearchHit> {
            val q = "$artist $title".trim()
            if (q.isBlank()) return emptyList()
            val encFull = URLEncoder.encode(q, StandardCharsets.UTF_8)
            val encTitle = URLEncoder.encode(title.ifBlank { artist }, StandardCharsets.UTF_8)
            return listOf(
                WebSearchHit(
                    title = "Tab4u search",
                    url = "https://www.tab4u.com/resultsSimple?tab=songs&q=$encFull",
                    host = "tab4u.com",
                    isHubPage = true,
                    sourcePriority = 0,
                ),
                WebSearchHit(
                    title = "Shironet search",
                    url = "https://shironet.mako.co.il/search?q=$encTitle",
                    host = "shironet.mako.co.il",
                    isHubPage = true,
                    sourcePriority = 0,
                ),
            )
        }

        internal fun rankSearchHits(
            rawHits: List<WebSearchHit>,
            artist: String = "",
            title: String = "",
        ): List<WebSearchHit> {
            val normArtist = artist.trim().lowercase()
            val normTitle = title.trim().lowercase()
            val artistSlug = normArtist.replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-')
            val titleSlug = normTitle.replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-')
            return rawHits.sortedByDescending { hit ->
                var score = hit.sourcePriority * 2
                val lowerTitle = hit.title.lowercase()
                val lowerUrl = hit.url.lowercase()
                if (PREFERRED_LYRICS_HOST_HINTS.any { hit.host == it || hit.host.endsWith(".$it") }) score += 2
                if (hit.host == "genius.com" || hit.host.endsWith(".genius.com")) score += 4
                if (hit.host == "songish.co" || hit.host.endsWith(".songish.co")) score += 4
                if (hit.host.endsWith("musixmatch.com")) score += 2
                if (lowerTitle.contains("lyrics") || lowerTitle.contains("מילים") ||
                    lowerTitle.contains("歌詞") || lowerTitle.contains("가사") ||
                    lowerTitle.contains("letra") || lowerTitle.contains("paroles") ||
                    lowerTitle.contains("текст") || lowerTitle.contains("كلمات")
                ) {
                    score += 1
                }
                // Strongly reward direct song hits where the requested artist/title match!
                // Never inflate synthetic hub/search pages above real direct song results.
                if (!hit.isHubPage) {
                    val titleSameScript = LyricsResultQualityScorer.dominantNonLatinScript(normTitle) ==
                        LyricsResultQualityScorer.dominantNonLatinScript(hit.title)
                    if (normTitle.isNotEmpty() && (
                            lowerTitle.contains(normTitle) ||
                                (titleSlug.length >= 3 && lowerUrl.contains(titleSlug)) ||
                                (titleSameScript && LyricsResultQualityScorer.titlesCompatible(normTitle, hit.title))
                            )
                    ) {
                        score += 4
                    }
                    val artistSameScript = LyricsResultQualityScorer.dominantNonLatinScript(normArtist) ==
                        LyricsResultQualityScorer.dominantNonLatinScript(hit.title)
                    if (normArtist.isNotEmpty() && (
                            lowerTitle.contains(normArtist) ||
                                (artistSlug.length >= 3 && lowerUrl.contains(artistSlug)) ||
                                (artistSameScript && LyricsResultQualityScorer.artistsCompatible(normArtist, hit.title))
                            )
                    ) {
                        score += 4
                    }
                }
                // Keep hub/search pages strictly below matching direct song pages for fallback Mini-Jev hops
                if (hit.isHubPage) score -= 5
                // Penalize fan edits / ultimate versions / cover accounts when an official page exists
                if (lowerTitle.contains("fan") || lowerUrl.contains("-fan-") || lowerTitle.contains("ultimate version") || lowerTitle.contains("cover")) {
                    score -= 4
                }
                // Demote translation / romanization pages below original-language lyrics sites (still kept as fallback)
                val isAltVariant = lowerUrl.contains("romanization") ||
                    lowerUrl.contains("-translation") ||
                    lowerUrl.contains("translations-") ||
                    lowerUrl.contains("ceviri") ||
                    lowerTitle.contains("romanized") ||
                    lowerTitle.contains("translation") ||
                    lowerTitle.contains("çeviri") ||
                    lowerTitle.contains("traducción") ||
                    lowerTitle.contains("traduction")
                if (isAltVariant && !normTitle.contains("translation") && !normTitle.contains("romanized")) {
                    score -= 6
                }
                score
            }
        }

        internal fun isLikelyHubUrl(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            val host = uri.host.orEmpty().lowercase().removePrefix("www.")
            val path = uri.path.orEmpty().lowercase().trimEnd('/')
            val query = uri.rawQuery.orEmpty().lowercase()
            return when {
                host.endsWith("bandcamp.com") ->
                    path.isEmpty() || path == "/music" || path == "/releases" || path.startsWith("/album/") || path.startsWith("/search")
                host == "genius.com" ->
                    path.startsWith("/artists/") || path.startsWith("/albums/") || path.startsWith("/search")
                host.endsWith("musixmatch.com") ->
                    path.startsWith("/artist/") || path.startsWith("/album/") || path.startsWith("/search")
                host.endsWith("shironet.mako.co.il") ->
                    path.startsWith("/search") || (path.startsWith("/artist") && !query.contains("wrkid="))
                host.endsWith("tab4u.com") ->
                    path.contains("resultssimple") || path.startsWith("/search")
                else -> false
            }
        }

        internal fun parseDdgHtmlResults(
            html: String,
            maxResults: Int = 6,
            artist: String = "",
            title: String = "",
        ): List<WebSearchHit> {
            val doc = Jsoup.parse(html)
            val rawHits = mutableListOf<WebSearchHit>()
            val seenUrls = HashSet<String>()
            for (anchor in doc.select("a.result__a")) {
                val targetUrl = unwrapDdgRedirect(anchor.attr("href")) ?: continue
                if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) continue
                val host = runCatching { URI(targetUrl).host.orEmpty() }.getOrDefault("")
                    .lowercase().removePrefix("www.")
                if (host.isEmpty()) continue
                if (SKIP_HOSTS.any { host == it || host.endsWith(".$it") }) continue
                if (!seenUrls.add(targetUrl)) continue
                rawHits += WebSearchHit(
                    title = anchor.text().trim(),
                    url = targetUrl,
                    host = host,
                    isHubPage = isLikelyHubUrl(targetUrl),
                )
            }
            return rankSearchHits(rawHits, artist = artist, title = title).take(maxResults)
        }

        internal fun unwrapDdgRedirect(href: String): String? {
            if (href.isBlank()) return null
            val normalized = if (href.startsWith("//")) "https:$href" else href
            val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
            val query = uri.rawQuery ?: return normalized
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val k = pair.substring(0, eq)
                if (k == "uddg") {
                    return runCatching {
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8)
                    }.getOrNull()
                }
            }
            return normalized
        }

        private fun isBotInterstitial(html: String): Boolean {
            val lower = html.take(4096).lowercase()
            return lower.contains("sorry, you have been blocked") ||
                lower.contains("just a moment...") ||
                lower.contains("attention required! | cloudflare") ||
                lower.contains("botmanager_support@radware.com")
        }
    }
}
