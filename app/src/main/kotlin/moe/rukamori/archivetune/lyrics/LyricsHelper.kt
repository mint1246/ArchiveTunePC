/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import moe.rukamori.archivetune.constants.EnablePaxsenixLyricsKey
import moe.rukamori.archivetune.constants.LyricsProviderOrderKey
import moe.rukamori.archivetune.constants.PaxsenixApiKeyKey
import moe.rukamori.archivetune.constants.PreferredLyricsProvider
import moe.rukamori.archivetune.constants.deserializeLyricsProviderOrder
import moe.rukamori.archivetune.db.entities.LyricsEntity.Companion.LYRICS_NOT_FOUND
import moe.rukamori.archivetune.models.MediaMetadata
import moe.rukamori.archivetune.utils.GlobalLog
import moe.rukamori.archivetune.utils.NetworkConnectivityObserver
import moe.rukamori.archivetune.utils.dataStore
import moe.rukamori.archivetune.utils.reportException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android lyrics lookup facade. Provider ordering, bounded concurrency, per-provider timeouts,
 * priority selection and cancellation now live in the headless [LyricsFetchCoordinator] in
 * `lyrics-sdk`; this class retains only platform concerns: enabled/ordered preferences, the
 * request cache, connectivity, logging and error reporting.
 */
@Singleton
class LyricsHelper
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val networkConnectivity: NetworkConnectivityObserver,
    ) {
        private val webAiProvider = WebAiLyricsProvider(context)

        private val baseProviders =
            listOf(
                BetterLyricsProvider,
                BetterLyricsPortatoProvider,
                YouLyPlusLyricsProvider,
                LrcLibLyricsProvider,
                KuGouLyricsProvider,
                MegalobizLyricsProvider,
                SimpMusicLyricsProvider,
                UnisonLyricsProvider,
                SpicyLyricsProvider,
                PaxsenixAppleMusicLyricsProvider,
                PaxsenixSpotifyLyricsProvider,
                PaxsenixMusixmatchLyricsProvider,
                YouTubeSubtitleLyricsProvider,
                YouTubeLyricsProvider,
                webAiProvider,
            )

        private val requestCache = LyricsRequestCache()
        private val fetchCoordinator =
            LyricsFetchCoordinator(
                LyricsFetchCoordinatorConfig(
                    normalize = ::normalizeForLookup,
                    isMeaningful = ::isMeaningfulLyrics,
                    onError = ::reportException,
                    onTimeout = { providerName, phase ->
                        GlobalLog.append(
                            Log.WARN,
                            "LyricsHelper",
                            "$providerName timed out during ${if (phase == "search") "lyrics search" else "automatic lookup"}",
                        )
                    },
                    isNetworkAvailable = ::isNetworkAvailable,
                ),
            )

        suspend fun getLyrics(
            mediaMetadata: MediaMetadata,
            preferredProviderOnly: Boolean = false,
            forceRefresh: Boolean = false,
        ): String {
            val activeProviders = orderedProviders().filter { it.isEnabled(context) }
            requestCache.alignProviderConfiguration(activeProviders.map(LyricsProvider::name))
            val providers = if (preferredProviderOnly) activeProviders.take(1) else activeProviders
            val request = mediaMetadata.toRequestKey(providers)
            return requestCache.getOrFetchSingle(
                request = request,
                forceRefresh = forceRefresh,
                cacheable = ::isMeaningfulLyrics,
            ) {
                GlobalLog.append(
                    Log.DEBUG,
                    "LyricsHelper",
                    "Fetching lyrics for ${mediaMetadata.title} (Artist: ${mediaMetadata.artists.joinToString { it.name }}, " +
                        "Album: ${mediaMetadata.album?.title})",
                )
                if (!isNetworkAvailable()) {
                    GlobalLog.append(Log.WARN, "LyricsHelper", "Network unavailable, aborting lyrics fetch")
                    LYRICS_NOT_FOUND
                } else {
                    val query = mediaMetadata.toQuery()
                    val standardProviders = providers.filterNot { it === webAiProvider }
                    val includeWebAi = providers.any { it === webAiProvider }
                    val standardResult =
                        if (standardProviders.isNotEmpty()) {
                            fetchCoordinator.fetchOrdered(standardProviders, query)
                        } else {
                            LYRICS_NOT_FOUND
                        }
                    if (isMeaningfulLyrics(standardResult) || !includeWebAi) {
                        standardResult
                    } else {
                        fetchWebAiFallback(query)
                    }
                }
            }
        }

        suspend fun getAllLyrics(
            mediaId: String,
            songTitle: String,
            songArtists: String,
            songAlbum: String?,
            duration: Int,
            forceRefresh: Boolean = false,
            callback: (LyricsResult) -> Unit,
        ) {
            searchAllLyrics(
                mediaId = mediaId,
                songTitle = songTitle,
                songArtists = songArtists,
                songAlbum = songAlbum,
                duration = duration,
                forceRefresh = forceRefresh,
                onProviderUpdate = {},
            ).forEach(callback)
        }

        suspend fun searchAllLyrics(
            mediaId: String,
            songTitle: String,
            songArtists: String,
            songAlbum: String?,
            duration: Int,
            forceRefresh: Boolean = false,
            onProviderUpdate: (LyricsProviderSearchUpdate) -> Unit,
        ): List<LyricsResult> {
            val providers = orderedProviders().filter { it.isEnabled(context) }
            requestCache.alignProviderConfiguration(providers.map(LyricsProvider::name))
            providers.forEachIndexed { index, provider ->
                onProviderUpdate(
                    LyricsProviderSearchUpdate(
                        providerIndex = index,
                        providerName = provider.name,
                        status = LyricsProviderSearchStatus.SEARCHING,
                    ),
                )
            }
            val request =
                LyricsRequestKey(
                    mediaId = mediaId,
                    title = songTitle,
                    artists = songArtists,
                    album = songAlbum,
                    duration = duration,
                    providers = providers.map(LyricsProvider::name),
                )
            var fetchedFresh = false
            val results =
                requestCache.getOrFetchSearch(
                    request = request,
                    forceRefresh = forceRefresh,
                ) {
                    fetchedFresh = true
                    val query =
                        LyricsQuery(
                            mediaId = mediaId,
                            title = songTitle,
                            artists = songArtists,
                            album = songAlbum,
                            duration = duration,
                        )
                    val webAiIndex = providers.indexOfFirst { it === webAiProvider }
                    val standardIndexed = providers.mapIndexedNotNull { idx, p -> if (p === webAiProvider) null else idx to p }
                    supervisorScope {
                        val standardDeferred =
                            async {
                                fetchCoordinator.searchAll(
                                    providers = standardIndexed.map { it.second },
                                    query = query,
                                    onProviderUpdate = { update ->
                                        val mappedIdx = standardIndexed.getOrNull(update.providerIndex)?.first ?: update.providerIndex
                                        onProviderUpdate(update.copy(providerIndex = mappedIdx))
                                    },
                                )
                            }
                        val webAiDeferred =
                            if (webAiIndex >= 0) {
                                async(Dispatchers.IO) {
                                    searchWebAiProvider(webAiIndex, query, onProviderUpdate)
                                }
                            } else {
                                null
                            }
                        standardDeferred.await() + webAiDeferred?.await().orEmpty()
                    }
                }

            if (!fetchedFresh) {
                val resultsByProvider = results.groupBy(LyricsResult::providerName)
                providers.forEachIndexed { index, provider ->
                    val providerResults = resultsByProvider[provider.name].orEmpty()
                    onProviderUpdate(
                        LyricsProviderSearchUpdate(
                            providerIndex = index,
                            providerName = provider.name,
                            status =
                                if (providerResults.isEmpty()) {
                                    LyricsProviderSearchStatus.NO_MATCH
                                } else {
                                    LyricsProviderSearchStatus.FOUND
                                },
                            results = providerResults,
                        ),
                    )
                }
            }
            return results
        }

        private fun normalizeForLookup(lyrics: String): String = LyricsUtils.lyricsOrNotFound(lyrics)

        private fun isMeaningfulLyrics(lyrics: String): Boolean = LyricsUtils.hasMeaningfulLyricsContent(lyrics)

        private fun isNetworkAvailable(): Boolean =
            try {
                networkConnectivity.isCurrentlyConnected()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportException(e)
                true
            }

        private suspend fun orderedProviders(): List<LyricsProvider> {
            val preferences = context.dataStore.data.first()
            val orderStr = preferences[LyricsProviderOrderKey]
            val orderedEnums = deserializeLyricsProviderOrder(orderStr)
            val providerMap: Map<PreferredLyricsProvider, LyricsProvider> =
                mapOf(
                    PreferredLyricsProvider.LRCLIB to LrcLibLyricsProvider,
                    PreferredLyricsProvider.KUGOU to KuGouLyricsProvider,
                    PreferredLyricsProvider.MEGALOBIZ to MegalobizLyricsProvider,
                    PreferredLyricsProvider.BETTER_LYRICS to BetterLyricsProvider,
                    PreferredLyricsProvider.BETTER_LYRICS_PORTATO to BetterLyricsPortatoProvider,
                    PreferredLyricsProvider.YOULY_PLUS to YouLyPlusLyricsProvider,
                    PreferredLyricsProvider.SIMPMUSIC to SimpMusicLyricsProvider,
                    PreferredLyricsProvider.PAXSENIX_APPLE_MUSIC to PaxsenixAppleMusicLyricsProvider,
                    PreferredLyricsProvider.PAXSENIX_SPOTIFY to PaxsenixSpotifyLyricsProvider,
                    PreferredLyricsProvider.PAXSENIX_MUSIXMATCH to PaxsenixMusixmatchLyricsProvider,
                    PreferredLyricsProvider.UNISON to UnisonLyricsProvider,
                    PreferredLyricsProvider.SPICY_LYRICS to SpicyLyricsProvider,
                    PreferredLyricsProvider.WEB_AI to webAiProvider,
                )
            val userOrdered = orderedEnums.mapNotNull { providerMap[it] }
            val rest = baseProviders.filterNot { it in userOrdered }
            val paxsenixEnabled = preferences[EnablePaxsenixLyricsKey] ?: true
            val paxsenixApiKeyConfigured = !preferences[PaxsenixApiKeyKey].isNullOrBlank()
            return (userOrdered + rest).filter { provider ->
                provider !in paxsenixProviders || (paxsenixEnabled && paxsenixApiKeyConfigured)
            }
        }

        fun clearCache() {
            requestCache.clear()
        }

        private fun MediaMetadata.toRequestKey(providers: List<LyricsProvider>): LyricsRequestKey =
            LyricsRequestKey(
                mediaId = id,
                title = title,
                artists = artists.joinToString { it.name },
                album = album?.title,
                duration = duration,
                providers = providers.map(LyricsProvider::name),
            )

        private fun MediaMetadata.toQuery(): LyricsQuery =
            LyricsQuery(
                mediaId = id,
                title = title,
                artists = artists.joinToString { it.name },
                album = album?.title,
                duration = duration,
            )

        private suspend fun fetchWebAiFallback(query: LyricsQuery): String =
            try {
                withTimeout(WEB_AI_TIMEOUT_MS) {
                    webAiProvider
                        .getLyrics(query.mediaId, query.title, query.artists, query.album, query.duration)
                        .fold(
                            onSuccess = { normalizeForLookup(it) },
                            onFailure = { LYRICS_NOT_FOUND },
                        )
                }
            } catch (_: TimeoutCancellationException) {
                GlobalLog.append(Log.WARN, "LyricsHelper", "${webAiProvider.name} timed out during automatic lookup")
                LYRICS_NOT_FOUND
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                reportException(error)
                LYRICS_NOT_FOUND
            }

        private suspend fun searchWebAiProvider(
            providerIndex: Int,
            query: LyricsQuery,
            onProviderUpdate: (LyricsProviderSearchUpdate) -> Unit,
        ): List<LyricsResult> {
            if (!isNetworkAvailable()) {
                onProviderUpdate(
                    LyricsProviderSearchUpdate(
                        providerIndex = providerIndex,
                        providerName = webAiProvider.name,
                        status = LyricsProviderSearchStatus.FAILED,
                    ),
                )
                return emptyList()
            }
            return try {
                withTimeout(WEB_AI_TIMEOUT_MS) {
                    val found =
                        webAiProvider
                            .getLyrics(query.mediaId, query.title, query.artists, query.album, query.duration)
                            .getOrNull()
                            ?.let(::normalizeForLookup)
                            ?.takeIf(::isMeaningfulLyrics)
                    val results = if (found != null) listOf(LyricsResult(webAiProvider.name, found)) else emptyList()
                    onProviderUpdate(
                        LyricsProviderSearchUpdate(
                            providerIndex = providerIndex,
                            providerName = webAiProvider.name,
                            status = if (results.isNotEmpty()) LyricsProviderSearchStatus.FOUND else LyricsProviderSearchStatus.NO_MATCH,
                            results = results,
                        ),
                    )
                    results
                }
            } catch (_: TimeoutCancellationException) {
                GlobalLog.append(Log.WARN, "LyricsHelper", "${webAiProvider.name} timed out during lyrics search")
                onProviderUpdate(
                    LyricsProviderSearchUpdate(
                        providerIndex = providerIndex,
                        providerName = webAiProvider.name,
                        status = LyricsProviderSearchStatus.TIMED_OUT,
                    ),
                )
                emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                reportException(error)
                onProviderUpdate(
                    LyricsProviderSearchUpdate(
                        providerIndex = providerIndex,
                        providerName = webAiProvider.name,
                        status = LyricsProviderSearchStatus.FAILED,
                    ),
                )
                emptyList()
            }
        }

        companion object {
            private const val WEB_AI_TIMEOUT_MS = 120_000L
            private val paxsenixProviders =
                setOf(
                    PaxsenixAppleMusicLyricsProvider,
                    PaxsenixSpotifyLyricsProvider,
                    PaxsenixMusixmatchLyricsProvider,
                )
        }
    }
