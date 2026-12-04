/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class WebSearchHit(
    val title: String,
    val url: String,
    val host: String,
    val isHubPage: Boolean = false,
    val sourcePriority: Int = 0,
)

/**
 * Android web lyrics search + page fetcher (DuckDuckGo HTML + Genius multi-search +
 * Bandcamp autocomplete + Letras Solr + Musixmatch direct + Hebrew hubs).
 */
open class AndroidWebLyricsSearchClient(
    private val httpClient: OkHttpClient = defaultClient(),
) {
    open suspend fun search(artist: String, title: String, maxResults: Int = 8): List<WebSearchHit> =
        coroutineScope {
            val cleanedRawTitle = cleanSearchTitle(title)
            val (effectiveArtist, effectiveTitle) = splitEmbeddedArtistTitle(artist, cleanedRawTitle)
            val queryCore = buildQueryCore(effectiveArtist, effectiveTitle)
            val script = AndroidLyricsQualityScorer.dominantNonLatinScript(queryCore)

            val ddgDeferred = async { runCatching { searchDuckDuckGo(artist, title, maxResults) }.getOrDefault(emptyList()) }
            val geniusDeferred = async { runCatching { searchGeniusApi(queryCore, effectiveArtist, effectiveTitle) }.getOrDefault(emptyList()) }
            val bandcampDeferred = async { runCatching { searchBandcampApi(effectiveArtist, effectiveTitle) }.getOrDefault(emptyList()) }
            val letrasDeferred = if (script == null) {
                async { runCatching { searchLetrasApi(queryCore, effectiveArtist, effectiveTitle) }.getOrDefault(emptyList()) }
            } else {
                null
            }
            val mxmDirect = buildMusixmatchDirectHit(effectiveArtist, effectiveTitle)
            val hebrewHubs = if (script == AndroidLyricsQualityScorer.NonLatinScript.HEBREW) {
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

    private suspend fun searchDuckDuckGo(artist: String, title: String, maxResults: Int): List<WebSearchHit> {
        val cleanedRawTitle = cleanSearchTitle(title)
        val (effectiveArtist, effectiveTitle) = splitEmbeddedArtistTitle(artist, cleanedRawTitle)
        val query = buildLocalizedQuery(artist, title)
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://html.duckduckgo.com/html/?q=$encoded"
        val body = executeGetText(url, connectTimeoutMs = 4_000, timeoutMs = 6_500) ?: return emptyList()
        return parseDdgHtmlResults(body, maxResults, artist = effectiveArtist, title = effectiveTitle)
    }

    private suspend fun searchGeniusApi(queryCore: String, artist: String, title: String): List<WebSearchHit> {
        if (queryCore.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(queryCore, "UTF-8")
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
                    val encoded = URLEncoder.encode(q, "UTF-8")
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
        val encoded = URLEncoder.encode(queryCore, "UTF-8")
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
    ): String? =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            try {
                val client =
                    httpClient.newBuilder()
                        .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        .callTimeout((connectTimeoutMs + timeoutMs).toLong(), TimeUnit.MILLISECONDS)
                        .build()
                val req = buildBrowserRequest(url)
                client.newCall(req).execute().use { resp ->
                    currentCoroutineContext().ensureActive()
                    if (!resp.isSuccessful) return@withContext null
                    readBoundedText(resp, maxBytes = 2 * 1024 * 1024)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

    open suspend fun fetchHtml(url: String): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            try {
                val isSlowOrigin = url.contains(".bandcamp.com", ignoreCase = true)
                val connectMs = if (isSlowOrigin) 6_000L else 4_500L
                val readMs = if (isSlowOrigin) 16_000L else 8_000L
                val client =
                    httpClient.newBuilder()
                        .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
                        .readTimeout(readMs, TimeUnit.MILLISECONDS)
                        .callTimeout(connectMs + readMs, TimeUnit.MILLISECONDS)
                        .build()
                val req = buildBrowserRequest(url)
                client.newCall(req).execute().use { resp ->
                    currentCoroutineContext().ensureActive()
                    if (!resp.isSuccessful) return@withContext null
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (contentType.isNotEmpty() && !contentType.contains("html") && !contentType.contains("text")) {
                        return@withContext null
                    }
                    val text = readBoundedText(resp, maxBytes = 2 * 1024 * 1024) ?: return@withContext null
                    if (text.length < 300 || isBotInterstitial(text)) return@withContext null
                    val finalUrl = resp.request.url.toString().ifBlank { url }
                    finalUrl to text
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

    private fun buildBrowserRequest(url: String): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", CHROME_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9,he;q=0.8,ja;q=0.7")
            .header("Upgrade-Insecure-Requests", "1")
            .build()

    private fun readBoundedText(response: okhttp3.Response, maxBytes: Int): String? {
        val body = response.body ?: return null
        val charset = body.contentType()?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
        val out = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (total < maxBytes) {
                val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (n < 0) break
                if (n > 0) {
                    out.write(buf, 0, n)
                    total += n
                }
            }
        }
        return out.toString(charset.name())
    }

    companion object {
        private const val CHROME_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"

        fun defaultClient(): OkHttpClient =
            OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .build()

        private val SKIP_HOSTS = setOf(
            "youtube.com", "youtu.be", "music.youtube.com",
            "open.spotify.com", "spotify.com", "music.apple.com", "shazam.com",
            "instagram.com", "facebook.com", "tiktok.com", "x.com", "twitter.com",
            "amazon.com", "soundcloud.com",
        )

        private val PREFERRED_LYRICS_HOST_HINTS = listOf(
            "genius.com", "shironet.mako.co.il", "tab4u.com", "songish.co",
            "matchlyric.com", "plyric.com", "bandcamp.com", "lyricstranslate.com",
            "vocaloidlyrics.miraheze.org", "j-lyric.net", "uta-net.com", "utaten.com",
            "letras.mus.br", "azlyrics.com", "wikisource.org", "fandom.com",
            "miraheze.org", "blogspot.com", "wordpress.com", "tumblr.com", "reddit.com",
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
            val keyword = when (AndroidLyricsQualityScorer.dominantNonLatinScript(queryCore)) {
                AndroidLyricsQualityScorer.NonLatinScript.HEBREW -> "מילים לשיר"
                AndroidLyricsQualityScorer.NonLatinScript.JAPANESE -> "歌詞"
                AndroidLyricsQualityScorer.NonLatinScript.KOREAN -> "가사"
                AndroidLyricsQualityScorer.NonLatinScript.CJK -> "歌词"
                AndroidLyricsQualityScorer.NonLatinScript.CYRILLIC -> "текст песни"
                AndroidLyricsQualityScorer.NonLatinScript.ARABIC -> "كلمات"
                AndroidLyricsQualityScorer.NonLatinScript.THAI -> "เนื้อเพลง"
                null -> "lyrics"
            }
            return "$queryCore $keyword".trim()
        }

        internal fun sanitizeBandcampUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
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
                            if (name.isNotEmpty() && (artist.isBlank() || AndroidLyricsQualityScorer.titlesCompatible(artist, name))) {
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
                val type = obj.optString("type").lowercase()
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
                        val titleOk = title.isBlank() || AndroidLyricsQualityScorer.titlesCompatible(title, name)
                        val sameScriptArtistMismatch = artist.isNotBlank() && bandName.isNotBlank() &&
                            AndroidLyricsQualityScorer.dominantNonLatinScript(artist) ==
                            AndroidLyricsQualityScorer.dominantNonLatinScript(bandName) &&
                            !AndroidLyricsQualityScorer.artistsCompatible(artist, bandName)
                        if (titleOk && !sameScriptArtistMismatch) {
                            val artistMatches = artist.isNotBlank() && bandName.isNotBlank() &&
                                AndroidLyricsQualityScorer.artistsCompatible(artist, bandName)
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
                            (AndroidLyricsQualityScorer.titlesCompatible(artist, name) ||
                                AndroidLyricsQualityScorer.titlesCompatible(artist, bandName))
                        val matchesTitle = title.isNotBlank() && AndroidLyricsQualityScorer.titlesCompatible(title, name)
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
                if (title.isNotBlank() && !AndroidLyricsQualityScorer.titlesCompatible(title, txt)) continue
                if (artist.isNotBlank() && !AndroidLyricsQualityScorer.titlesCompatible(artist, art)) continue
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
            val encFull = URLEncoder.encode(q, "UTF-8")
            val encTitle = URLEncoder.encode(title.ifBlank { artist }, "UTF-8")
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
                if (!hit.isHubPage) {
                    val titleSameScript = AndroidLyricsQualityScorer.dominantNonLatinScript(normTitle) ==
                        AndroidLyricsQualityScorer.dominantNonLatinScript(hit.title)
                    if (normTitle.isNotEmpty() && (
                            lowerTitle.contains(normTitle) ||
                                (titleSlug.length >= 3 && lowerUrl.contains(titleSlug)) ||
                                (titleSameScript && AndroidLyricsQualityScorer.titlesCompatible(normTitle, hit.title))
                            )
                    ) {
                        score += 4
                    }
                    val artistSameScript = AndroidLyricsQualityScorer.dominantNonLatinScript(normArtist) ==
                        AndroidLyricsQualityScorer.dominantNonLatinScript(hit.title)
                    if (normArtist.isNotEmpty() && (
                            lowerTitle.contains(normArtist) ||
                                (artistSlug.length >= 3 && lowerUrl.contains(artistSlug)) ||
                                (artistSameScript && AndroidLyricsQualityScorer.artistsCompatible(normArtist, hit.title))
                            )
                    ) {
                        score += 4
                    }
                }
                if (hit.isHubPage) score -= 5
                if (lowerTitle.contains("fan") || lowerUrl.contains("-fan-") || lowerTitle.contains("ultimate version") || lowerTitle.contains("cover")) {
                    score -= 4
                }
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
                        URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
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
