/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.constants.HideExplicitKey
import moe.rukamori.archivetune.constants.HideVideoKey
import moe.rukamori.archivetune.db.MusicDatabase
import moe.rukamori.archivetune.db.entities.Song
import moe.rukamori.archivetune.di.DownloadCache
import moe.rukamori.archivetune.di.PlayerCache
import moe.rukamori.archivetune.extensions.filterExplicit
import moe.rukamori.archivetune.extensions.filterVideo
import moe.rukamori.archivetune.utils.dataStore
import java.time.LocalDateTime
import javax.inject.Inject

@OptIn(FlowPreview::class)
@HiltViewModel
class CachePlaylistViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val database: MusicDatabase,
        @PlayerCache private val playerCache: Cache,
        @DownloadCache private val downloadCache: Cache,
    ) : ViewModel() {
        private val manualRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        private val filterPrefs: Flow<Pair<Boolean, Boolean>> =
            context.dataStore.data
                .map { prefs -> (prefs[HideExplicitKey] ?: false) to (prefs[HideVideoKey] ?: false) }
                .distinctUntilChanged()

        private val cacheUpdates: Flow<Unit> =
            callbackFlow {
                val trackedPlayerKeys = mutableSetOf<String>()
                val trackedDownloadKeys = mutableSetOf<String>()
                val lock = Any()

                val listener =
                    object : Cache.Listener {
                        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
                            trySend(Unit)
                        }

                        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
                            trySend(Unit)
                        }

                        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit
                    }

                fun syncListeners() {
                    synchronized(lock) {
                        val currentPlayerKeys = runCatching { playerCache.keys.toSet() }.getOrDefault(emptySet())
                        for (key in currentPlayerKeys - trackedPlayerKeys) {
                            runCatching { playerCache.addListener(key, listener) }
                            trackedPlayerKeys += key
                        }
                        for (key in trackedPlayerKeys - currentPlayerKeys) {
                            runCatching { playerCache.removeListener(key, listener) }
                            trackedPlayerKeys -= key
                        }

                        val currentDownloadKeys = runCatching { downloadCache.keys.toSet() }.getOrDefault(emptySet())
                        for (key in currentDownloadKeys - trackedDownloadKeys) {
                            runCatching { downloadCache.addListener(key, listener) }
                            trackedDownloadKeys += key
                        }
                        for (key in trackedDownloadKeys - currentDownloadKeys) {
                            runCatching { downloadCache.removeListener(key, listener) }
                            trackedDownloadKeys -= key
                        }
                    }
                }

                syncListeners()
                trySend(Unit)

                awaitClose {
                    synchronized(lock) {
                        trackedPlayerKeys.forEach { key -> runCatching { playerCache.removeListener(key, listener) } }
                        trackedDownloadKeys.forEach { key -> runCatching { downloadCache.removeListener(key, listener) } }
                        trackedPlayerKeys.clear()
                        trackedDownloadKeys.clear()
                    }
                }
            }.debounce(1_000L)

        val cachedSongs: StateFlow<List<Song>> =
            combine(
                merge(cacheUpdates, manualRefresh).onStart { emit(Unit) },
                filterPrefs,
            ) { _, (hideExplicit, hideVideo) ->
                loadCachedSongs(hideExplicit = hideExplicit, hideVideo = hideVideo)
            }.flowOn(Dispatchers.IO)
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(5_000L),
                    initialValue = emptyList(),
                )

        private suspend fun loadCachedSongs(
            hideExplicit: Boolean,
            hideVideo: Boolean,
        ): List<Song> =
            withContext(Dispatchers.IO) {
                val cachedIds = playerCache.keys.toSet()
                val downloadedIds = downloadCache.keys.toSet()
                val pureCacheIds = cachedIds.subtract(downloadedIds)

                val songs =
                    if (pureCacheIds.isNotEmpty()) {
                        database.getSongsByIds(pureCacheIds.toList())
                    } else {
                        emptyList()
                    }

                val completeSongs =
                    songs.filter {
                        val contentLength = it.format?.contentLength
                        contentLength != null && playerCache.isCached(it.song.id, 0, contentLength)
                    }

                val now = LocalDateTime.now()
                val needsDateDownload = completeSongs.filter { it.song.dateDownload == null }
                if (needsDateDownload.isNotEmpty()) {
                    database.query {
                        needsDateDownload.forEach {
                            update(it.song.copy(dateDownload = now))
                        }
                    }
                }

                completeSongs
                    .map { song ->
                        if (song.song.dateDownload == null) {
                            song.copy(song = song.song.copy(dateDownload = now))
                        } else {
                            song
                        }
                    }.sortedByDescending { it.song.dateDownload }
                    .filterExplicit(hideExplicit)
                    .filterVideo(hideVideo)
            }

        fun removeSongFromCache(songId: String) {
            playerCache.removeResource(songId)
            manualRefresh.tryEmit(Unit)
        }
    }
