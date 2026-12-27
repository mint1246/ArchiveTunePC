/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.lyrics.LyricsRequestCache
import moe.rukamori.archivetune.lyrics.LyricsRequestKey

/**
 * The Android YouLyPlus endpoint/mirror order backed by `lyrics-sdk` [LyricsRequestCache]
 * single-flight coalescing + byte-bounded LRU caching, retaining LRCLIB's exact default fallback.
 */
class AndroidLyricsRepository(
    private val client: HttpClient,
    private val fallback: LyricsRepository = LrclibLyricsRepository(client),
) : LyricsRepository {
    private val requestCache = LyricsRequestCache()
    private val keysMutex = Mutex()
    private val activeKeys = LinkedHashSet<LyricsRequestKey>()
    private val negativeCacheMutex = Mutex()
    private val negativeCache = linkedMapOf<String, Long>()
    private val mirrorCircuitMutex = Mutex()
    private val mirrorCooldownUntil = mutableMapOf<String, Long>()
    private var closed = false
    private var enableYouLyPlus: Boolean = true
    private var enableLrclib: Boolean = true

    fun setEnabledProviders(youLyPlus: Boolean, lrclib: Boolean) {
        enableYouLyPlus = youLyPlus
        enableLrclib = lrclib
    }

    private fun negativeCacheKey(track: MusicTrack): String {
        val title = track.title.trim().take(300).lowercase()
        val artist = track.artist.trim().take(300).lowercase()
        val durationSec = track.durationMs?.div(1_000L) ?: -1L
        return "$title\u0000$artist\u0000$durationSec"
    }

    override suspend fun fetch(track: MusicTrack): List<LyricsLine> {
        if (closed) throw LyricsException(LyricsError.CLOSED)
        if (!enableYouLyPlus && !enableLrclib) throw LyricsException(LyricsError.NOT_FOUND)
        val negKey = negativeCacheKey(track)
        val now = currentEpochMillis()
        val cachedMiss = negativeCacheMutex.withLock {
            val expiresAt = negativeCache[negKey]
            if (expiresAt != null && expiresAt > now) {
                true
            } else {
                if (expiresAt != null) negativeCache.remove(negKey)
                false
            }
        }
        if (cachedMiss) throw LyricsException(LyricsError.NOT_FOUND)
        var lastError: LyricsException? = null
        if (enableYouLyPlus) {
            try {
                return wordLyrics(track, track.albumName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: LyricsException) {
                lastError = e
            }
        }
        if (enableLrclib) {
            try {
                return fallback.fetch(track)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: LyricsException) {
                lastError = e
                // Smart search fallback when strict /api/get misses due to featured artist / remaster tags
                if (e.reason == LyricsError.NOT_FOUND || e.reason == LyricsError.IDENTITY_MISMATCH) {
                    val fuzzy = smartLrclibFallback(track)
                    if (fuzzy != null) return fuzzy
                }
            }
        }
        val finalError = lastError ?: LyricsException(LyricsError.NOT_FOUND)
        if (finalError.reason == LyricsError.NOT_FOUND || finalError.reason == LyricsError.IDENTITY_MISMATCH) {
            negativeCacheMutex.withLock {
                negativeCache.remove(negKey)
                negativeCache[negKey] = currentEpochMillis() + NEGATIVE_CACHE_TTL_MS
                while (negativeCache.size > MAX_NEGATIVE_CACHE_ENTRIES) {
                    negativeCache.remove(negativeCache.keys.first())
                }
            }
        }
        throw finalError
    }

    private suspend fun smartLrclibFallback(track: MusicTrack): List<LyricsLine>? {
        val cleanedTitle = stripTrackNoise(track.title)
        val primaryArtist = track.artist.split(",", "&", "feat.", "ft.", " x ", ignoreCase = true)
            .firstOrNull()?.trim().orEmpty().ifBlank { track.artist.trim() }
        if (cleanedTitle.isBlank() || primaryArtist.isBlank()) return null
        val candidates = try {
            fallback.searchVersions(track.copy(title = cleanedTitle, artist = primaryArtist), track.albumName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        val normTitle = normalizeSearchKey(cleanedTitle)
        val normArtist = normalizeSearchKey(primaryArtist)
        val targetDurationSec = track.durationMs?.div(1000.0)
        val best = candidates
            .filter { cand ->
                val ct = normalizeSearchKey(stripTrackNoise(cand.title))
                val ca = normalizeSearchKey(cand.artist)
                val titleOk = ct == normTitle || ct.contains(normTitle) || normTitle.contains(ct)
                val artistOk = ca.contains(normArtist) || normArtist.contains(ca)
                val durationOk = targetDurationSec == null || cand.durationSeconds == null ||
                    kotlin.math.abs(cand.durationSeconds - targetDurationSec) <= 8.0
                titleOk && artistOk && durationOk
            }
            .sortedWith(
                compareByDescending<LyricsVersion> { it.isSynced }
                    .thenBy { cand ->
                        if (targetDurationSec != null && cand.durationSeconds != null) {
                            kotlin.math.abs(cand.durationSeconds - targetDurationSec)
                        } else 100.0
                    },
            )
            .firstOrNull() ?: return null
        return try {
            fallback.fetchVersion(best)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun stripTrackNoise(value: String): String = value
        .replace(Regex("""\s*[\[(](?:feat\.?|ft\.?|official|audio|video|lyric|remaster|deluxe|explicit|clean)[^)\]]*[\])]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*-\s*(?:remaster(?:ed)?|single|radio edit|album version|explicit|clean).*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun normalizeSearchKey(value: String): String =
        value.lowercase().replace(Regex("""[^\p{L}\p{N}\s]"""), "").replace(Regex("""\s+"""), " ").trim()

    override suspend fun searchVersions(track: MusicTrack) = searchVersions(track, null)

    override suspend fun searchVersions(track: MusicTrack, album: String?): List<LyricsVersion> = supervisorScope {
        val timed = async {
            try {
                val lines = wordLyrics(track, album)
                val text = lines.joinToString("\n") { it.text }
                listOf(
                    LyricsVersion(
                        id = 0,
                        title = track.title,
                        artist = track.artist,
                        album = album,
                        durationSeconds = track.durationMs?.div(1000.0),
                        isSynced = lines.any { it.startTimeMs != null },
                        provider = LyricsProvider.YOULY_PLUS,
                        wordTimed = lines.any { it.words.isNotEmpty() },
                        preview = text.take(250),
                        lineCount = lines.size,
                        characterCount = text.length,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LyricsException) {
                emptyList()
            }
        }
        val other = async {
            try {
                fallback.searchVersions(track, album)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LyricsException) {
                emptyList()
            }
        }
        (timed.await() + other.await()).take(51)
    }

    override suspend fun fetchVersion(version: LyricsVersion): List<LyricsLine> =
        if (version.provider == LyricsProvider.YOULY_PLUS) {
            wordLyrics(
                MusicTrack(
                    "lyrics-selection",
                    version.title,
                    version.artist,
                    durationMs = version.durationSeconds?.times(1000)?.toLong(),
                ),
                version.album,
            )
        } else {
            fallback.fetchVersion(version)
        }

    private suspend fun wordLyrics(track: MusicTrack, album: String?): List<LyricsLine> {
        if (closed) throw LyricsException(LyricsError.CLOSED)
        if (track.title.isBlank() || track.artist.isBlank()) throw LyricsException(LyricsError.MISSING_METADATA)
        val title = track.title.trim().take(300)
        val artist = track.artist.trim().take(300)
        val cleanAlbum = album?.trim()?.take(300)
        val durationSec = track.durationMs?.div(1_000L)?.toInt() ?: -1
        val requestKey = LyricsRequestKey(
            mediaId = "$title\u0000$artist",
            title = title,
            artists = artist,
            album = cleanAlbum,
            duration = durationSec,
            providers = listOf("YouLyPlus"),
        )
        keysMutex.withLock {
            activeKeys.remove(requestKey)
            activeKeys.add(requestKey)
            while (activeKeys.size > MAX_TRACKED_KEYS) {
                activeKeys.remove(activeKeys.first())
            }
        }
        val rawBody = requestCache.getOrFetchSingle(
            request = requestKey,
            forceRefresh = false,
            cacheable = { it.isNotBlank() },
        ) {
            withTimeoutOrNull(20_000L) {
                for (base in mirrors) {
                    currentCoroutineContext().ensureActive()
                    val nowMs = currentEpochMillis()
                    val inCooldown = mirrorCircuitMutex.withLock {
                        val until = mirrorCooldownUntil[base] ?: 0L
                        if (until > nowMs) true else {
                            if (until != 0L) mirrorCooldownUntil.remove(base)
                            false
                        }
                    }
                    if (inCooldown) continue
                    try {
                        var statusCode = -1
                        val body = withTimeoutOrNull(4_000L) {
                            val response = client.get("$base/v2/lyrics/get") {
                                parameter("title", title)
                                parameter("artist", artist)
                                cleanAlbum?.takeIf { it.isNotBlank() }?.let { parameter("album", it) }
                                track.durationMs?.takeIf { it > 0 }?.let { parameter("duration", it / 1000) }
                                header("Accept", "application/json")
                                header("User-Agent", "ArchiveTune")
                            }
                            statusCode = response.status.value
                            if (statusCode !in 200..299) null else response.bodyAsText()
                        }
                        if (body == null) {
                            // Trip circuit breaker on timeout (statusCode == -1) or server error (5xx), not healthy 404s.
                            if (statusCode == -1 || statusCode >= 500) {
                                mirrorCircuitMutex.withLock {
                                    mirrorCooldownUntil[base] = currentEpochMillis() + MIRROR_COOLDOWN_MS
                                }
                            }
                            continue
                        }
                        mirrorCircuitMutex.withLock { mirrorCooldownUntil.remove(base) }
                        val parsed = decodeYouLyPlusTimeline(body)
                        if (parsed.isNotEmpty()) return@withTimeoutOrNull body
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Trip circuit breaker for failed/unreachable mirror; try the next mirror.
                        mirrorCircuitMutex.withLock {
                            mirrorCooldownUntil[base] = currentEpochMillis() + MIRROR_COOLDOWN_MS
                        }
                    }
                }
                null
            } ?: throw LyricsException(LyricsError.NOT_FOUND)
        }
        return decodeYouLyPlusTimeline(rawBody)
    }

    override suspend fun invalidate(track: MusicTrack) {
        val title = track.title.trim().take(300)
        val artist = track.artist.trim().take(300)
        val negKey = negativeCacheKey(track)
        negativeCacheMutex.withLock { negativeCache.remove(negKey) }
        val toInvalidate = keysMutex.withLock {
            val matched = activeKeys.filter { it.title == title && it.artists == artist }
            matched.forEach(activeKeys::remove)
            matched
        }
        toInvalidate.forEach(requestCache::invalidate)
        fallback.invalidate(track)
    }

    override fun close() {
        closed = true
        requestCache.clear()
        negativeCache.clear()
        mirrorCooldownUntil.clear()
        fallback.close()
        client.close()
    }

    private companion object {
        const val MAX_TRACKED_KEYS = 64
        const val MAX_NEGATIVE_CACHE_ENTRIES = 128
        const val NEGATIVE_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        const val MIRROR_COOLDOWN_MS = 5L * 60L * 1000L
        val mirrors = listOf(
            "https://lyricsplus.binimum.org",
            "https://lyricsplus.prjktla.my.id",
            "https://lyricsplus.prjktla.workers.dev",
            "https://lyricsplus.atomix.one",
            "https://lyricsplus-seven.vercel.app",
        )
    }
}
