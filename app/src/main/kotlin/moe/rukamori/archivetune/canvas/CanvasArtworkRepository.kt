/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.canvas

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.canvas.models.CanvasArtwork
import moe.rukamori.archivetune.canvas.models.matchesSongIdentity
import moe.rukamori.archivetune.ui.player.CanvasArtworkPlaybackCache
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CanvasArtworkRepository @Inject constructor(
    private val spotifyCanvas: SpotifyCanvasRepository,
) {
    private val mutableRevision = MutableStateFlow(0L)
    val revision = mutableRevision.asStateFlow()
    val spotifyConnected = spotifyCanvas.connected
    private val negativeCache = ConcurrentHashMap<String, Long>()

    suspend fun resolve(
        request: CanvasPlaybackRequest,
        policy: CanvasPolicy,
        forceRefresh: Boolean = false,
    ): CanvasArtwork? = withContext(Dispatchers.IO) {
        if (request.mediaId.isBlank()) return@withContext null
        val source = policy.configuration.source
        val negativeKey =
            "${request.mediaId}|${source.name}|${request.requireVertical}|${request.storefront.trim().lowercase(Locale.ROOT)}"
        if (forceRefresh) {
            negativeCache.remove(negativeKey)
        } else {
            val cached = CanvasArtworkPlaybackCache.get(request.mediaId, preferCachedOnly = true)
            if (cached != null && source.accepts(cached.source) && cached.matches(request)) {
                return@withContext cached.copy(static = if (policy.networkAllowed) cached.static else null)
            }
            val negativeUntil = negativeCache[negativeKey]
            if (negativeUntil != null) {
                if (negativeUntil > System.currentTimeMillis()) {
                    return@withContext null
                } else {
                    negativeCache.remove(negativeKey)
                }
            }
        }
        if (!policy.networkAllowed) return@withContext null
        CanvasNetworkAccess.check()
        val songTitle = normalizeCanvasSongTitle(request.title)
        val artistName = normalizeCanvasArtistName(request.artist)
        val candidates =
            listOf(
                songTitle to artistName,
                request.title.trim() to artistName,
                songTitle to request.artist.trim(),
                request.title.trim() to request.artist.trim(),
            ).filter { (song, artist) -> song.isNotBlank() && artist.isNotBlank() }
                .distinctBy { (song, artist) ->
                    song.lowercase(Locale.ROOT) to artist.lowercase(Locale.ROOT)
                }
        var hadTransientFailure = false
        val fetched = providers.firstNotNullOfOrNull { provider ->
            if (!source.accepts(provider) || (provider == CanvasSource.TIDAL && request.requireVertical)) {
                return@firstNotNullOfOrNull null
            }
            try {
                val providerResult = withTimeoutOrNull(if (provider == CanvasSource.SPOTIFY) 45_000L else 20_000L) {
                    candidates.firstNotNullOfOrNull { (song, artist) ->
                        CanvasNetworkAccess.check(provider)
                        when (provider) {
                            CanvasSource.BETTER_LYRICS, CanvasSource.APPLE_MUSIC -> ArchiveTuneCanvas.getBySongArtist(
                                song = song,
                                artist = artist,
                                storefront = request.storefront,
                                source = provider,
                                requireVertical = request.requireVertical,
                                forceRefresh = forceRefresh,
                            )
                            CanvasSource.TIDAL -> TidalCanvasProvider.getBySongArtist(song, artist, request.storefront)
                            CanvasSource.SPOTIFY -> spotifyCanvas.getBySongArtist(song, artist)
                            CanvasSource.ALL -> error("Canvas lookup requires one provider")
                        }?.takeIf { it.matches(request) }
                    }
                }
                providerResult
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                hadTransientFailure = true
                Timber.w(error, "Canvas lookup failed: %s", provider)
                null
            }
        }
        if (fetched == null) {
            if (!hadTransientFailure) {
                if (negativeCache.size >= NEGATIVE_CACHE_MAX_SIZE) {
                    val now = System.currentTimeMillis()
                    negativeCache.entries.removeIf { it.value <= now }
                    if (negativeCache.size >= NEGATIVE_CACHE_MAX_SIZE) negativeCache.clear()
                }
                negativeCache[negativeKey] = System.currentTimeMillis() + NEGATIVE_CACHE_TTL_MS
            }
            return@withContext null
        }
        negativeCache.remove(negativeKey)
        CanvasNetworkAccess.check(fetched.source)
        val artwork = if (forceRefresh) {
            CanvasArtworkPlaybackCache.replace(request.mediaId, fetched, preferVertical = request.requireVertical)
        } else {
            CanvasArtworkPlaybackCache.put(request.mediaId, fetched, preferVertical = request.requireVertical)
        }
        if (forceRefresh) mutableRevision.update { it + 1 }
        artwork
    }

    private companion object {
        const val NEGATIVE_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        const val NEGATIVE_CACHE_MAX_SIZE = 512
        val providers = listOf(CanvasSource.BETTER_LYRICS, CanvasSource.APPLE_MUSIC, CanvasSource.TIDAL, CanvasSource.SPOTIFY)
    }
}

private fun CanvasArtwork.matches(request: CanvasPlaybackRequest): Boolean =
    matchesSongIdentity(request.title, request.artist) &&
        !(if (request.requireVertical) preferredVerticalAnimationUrl else preferredAnimationUrl).isNullOrBlank()

private fun normalizeCanvasSongTitle(raw: String): String {
    val stripped =
        raw
            .replace(Regex("\\s*\\[[^]]*]"), "")
            .replace(
                Regex(
                    "\\s*\\((?:feat\\.?|ft\\.?|featuring|with)\\b[^)]*\\)",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            ).replace(
                Regex(
                    "\\s*\\((?:official\\s*)?(?:music\\s*)?(?:video|mv|lyrics?|audio|visualizer|live|remaster(?:ed)?|version|edit|mix|remix)[^)]*\\)",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            ).replace(
                Regex(
                    "\\s*-\\s*(?:official\\s*)?(?:music\\s*)?(?:video|mv|lyrics?|audio|visualizer|live|remaster(?:ed)?|version|edit|mix|remix)\\b.*$",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            ).replace(Regex("\\s+"), " ")
            .trim()

    return stripped
        .trim('-')
        .replace(Regex("\\s+"), " ")
        .trim()
}

private fun normalizeCanvasArtistName(raw: String): String {
    val first =
        raw
            .split(
                Regex(
                    "(?:\\s*,\\s*|\\s*&\\s*|\\s+x\\s+|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b)",
                    RegexOption.IGNORE_CASE,
                ),
                limit = 2,
            ).firstOrNull()
            .orEmpty()

    return first.replace(Regex("\\s+"), " ").trim()
}
