package moe.rukamori.archivetune.shared

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.sdk.lifecycle.SdkLifecycle

data class LyricsState(
    val trackId: String? = null,
    val loading: Boolean = false,
    val lines: List<LyricsLine> = emptyList(),
    val error: LyricsError? = null,
    val source: LyricsSource = LyricsSource.DEFAULT,
    val selectedVersion: LyricsVersion? = null,
    val versions: List<LyricsVersion> = emptyList(),
    val versionsLoading: Boolean = false,
    val versionLoading: Boolean = false,
    val versionError: LyricsError? = null,
) {
    fun activeLine(positionMs: Long): Int? = LyricsTimeline.activeLine(lines, positionMs)
    fun activeLines(positionMs: Long): IntRange? = LyricsTimeline.activeLines(lines, positionMs)
}

/**
 * Playback-independent, application-owned selection and load state backed by `sdk-lifecycle`
 * and `lyrics-sdk`. Switching tracks cancels the previous request and generation-guards even
 * against a repository that ignores cancellation. Call from the UI/main scope.
 */
class LyricsController(
    private val repository: LyricsRepository,
    scope: CoroutineScope,
    private val diskCache: PersistentLyricsCache? = null,
) : AutoCloseable {
    private val lifecycle = SdkLifecycle.forScope(scope)
    private val workerScope = lifecycle.scope()
    private val mutableState = MutableStateFlow(LyricsState())
    val state: StateFlow<LyricsState> = mutableState.asStateFlow()

    private var selectionJob: Job? = null
    private var selectionGeneration = 0L
    private var currentTrack: MusicTrack? = null
    private var searchJob: Job? = null
    private var versionJob: Job? = null
    private var searchGeneration = 0L
    private var versionGeneration = 0L
    private var pendingVersion: LyricsVersion? = null
    private val selections = linkedMapOf<MusicTrack, Pair<LyricsVersion, List<LyricsLine>>>()

    init {
        diskCache?.attachScope(workerScope)
        lifecycle.register(AutoCloseable { repository.close() })
    }

    fun select(track: MusicTrack?, refresh: Boolean = false, fetchRemote: Boolean = true) {
        if (lifecycle.isClosed) return
        currentTrack = track
        searchJob?.cancel()
        versionJob?.cancel()
        ++searchGeneration
        ++versionGeneration
        val generation = ++selectionGeneration
        selectionJob?.cancel()
        mutableState.value = if (track == null) LyricsState()
        else LyricsState(trackId = track.id, loading = fetchRemote)
        if (track == null) return
        if (!refresh) {
            val saved = selections.remove(track)
            if (saved != null) {
                selections[track] = saved
                mutableState.value = LyricsState(
                    trackId = track.id,
                    lines = saved.second,
                    source = saved.first.source(),
                    selectedVersion = saved.first,
                )
                return
            }
        }

        selectionJob = workerScope.launch {
            try {
                if (refresh) {
                    selections.remove(track)
                    diskCache?.remove(track.id)
                    repository.invalidate(track)
                } else {
                    val cached = diskCache?.get(track.id)
                    if (cached != null) {
                        if (lifecycle.isClosed || generation != selectionGeneration) return@launch
                        mutableState.value = LyricsState(
                            trackId = track.id,
                            lines = cached.lines,
                            source = cached.source,
                            selectedVersion = cached.selectedVersion,
                        )
                        return@launch
                    }
                    if (diskCache?.isNotFoundCached(track.id) == true) {
                        if (lifecycle.isClosed || generation != selectionGeneration) return@launch
                        mutableState.value = LyricsState(trackId = track.id, error = LyricsError.NOT_FOUND)
                        return@launch
                    }
                    if (!fetchRemote) {
                        if (lifecycle.isClosed || generation != selectionGeneration) return@launch
                        mutableState.value = LyricsState(trackId = track.id, loading = false)
                        return@launch
                    }
                }
                val lines = repository.fetch(track)
                if (lifecycle.isClosed || generation != selectionGeneration) return@launch
                val resolvedSource =
                    if (lines.any { it.words.isNotEmpty() }) LyricsSource.YOULY_PLUS else LyricsSource.DEFAULT
                if (lines.isNotEmpty()) {
                    diskCache?.put(
                        track.id,
                        CachedLyricsEntry(lines = lines, source = resolvedSource, selectedVersion = null),
                    )
                }
                mutableState.value = LyricsState(
                    trackId = track.id,
                    lines = lines,
                    source = resolvedSource,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: LyricsException) {
                if (failure.reason == LyricsError.NOT_FOUND) {
                    diskCache?.putNotFound(track.id)
                }
                if (!lifecycle.isClosed && generation == selectionGeneration) {
                    mutableState.value = LyricsState(trackId = track.id, error = failure.reason)
                }
            } catch (_: Exception) {
                if (!lifecycle.isClosed && generation == selectionGeneration) {
                    mutableState.value = LyricsState(trackId = track.id, error = LyricsError.NETWORK)
                }
            }
        }
    }

    /** Search the current track; repeated calls while searching share the in-flight request. */
    fun searchVersions(track: MusicTrack? = currentTrack) {
        if (lifecycle.isClosed || track == null || track != currentTrack || searchJob?.isActive == true) return
        searchVersionsFor(track, track, null)
    }

    fun searchVersions(title: String, artist: String, album: String?) {
        val track = currentTrack ?: return
        if (lifecycle.isClosed || title.isBlank() || artist.isBlank()) return
        searchJob?.cancel()
        searchVersionsFor(track, track.copy(title = title.trim(), artist = artist.trim()), album?.trim())
    }

    private fun searchVersionsFor(track: MusicTrack, query: MusicTrack, album: String?) {
        val generation = ++searchGeneration
        mutableState.value = mutableState.value.copy(versionsLoading = true, versionError = null)
        searchJob = workerScope.launch {
            try {
                val versions = repository.searchVersions(query, album)
                if (!lifecycle.isClosed && generation == searchGeneration && currentTrack == track) {
                    mutableState.value = mutableState.value.copy(versions = versions, versionsLoading = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!lifecycle.isClosed && generation == searchGeneration && currentTrack == track) {
                    mutableState.value = mutableState.value.copy(
                        versionsLoading = false,
                        versionError = (e as? LyricsException)?.reason ?: LyricsError.NETWORK,
                    )
                }
            }
        }
    }

    /** Explicit selection is authoritative; previous lyrics remain visible until it succeeds. */
    fun selectVersion(version: LyricsVersion) {
        val track = currentTrack ?: return
        if (lifecycle.isClosed) return
        if (versionJob?.isActive == true && pendingVersion == version) return
        versionJob?.cancel()
        selectionJob?.cancel()
        ++selectionGeneration
        val generation = ++versionGeneration
        pendingVersion = version
        mutableState.value = mutableState.value.copy(loading = false, versionLoading = true, versionError = null)
        versionJob = workerScope.launch {
            try {
                val lines = repository.fetchVersion(version)
                if (lifecycle.isClosed || generation != versionGeneration || currentTrack != track) return@launch
                selections.remove(track)
                selections[track] = version to lines
                while (selections.size > 24) selections.remove(selections.keys.first())
                val resolvedSource = version.source()
                if (lines.isNotEmpty()) {
                    diskCache?.put(
                        track.id,
                        CachedLyricsEntry(lines = lines, source = resolvedSource, selectedVersion = version),
                    )
                }
                mutableState.value = mutableState.value.copy(
                    lines = lines,
                    error = null,
                    versionLoading = false,
                    source = resolvedSource,
                    selectedVersion = version,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!lifecycle.isClosed && generation == versionGeneration && currentTrack == track) {
                    mutableState.value = mutableState.value.copy(
                        versionLoading = false,
                        versionError = (e as? LyricsException)?.reason ?: LyricsError.NETWORK,
                    )
                }
            }
        }
    }

    fun setProviderPreferences(enableYouLyPlus: Boolean, enableLrclib: Boolean) {
        (repository as? AndroidLyricsRepository)?.setEnabledProviders(enableYouLyPlus, enableLrclib)
    }

    fun editLyrics(rawText: String) {
        val track = currentTrack ?: return
        if (lifecycle.isClosed) return
        selectionJob?.cancel()
        versionJob?.cancel()
        ++selectionGeneration
        ++versionGeneration
        val trimmed = rawText.trim()
        val parsed = LyricsTimeline.parseSynced(trimmed).takeIf { lines -> lines.any { it.text.isNotBlank() } }
            ?: LyricsTimeline.parsePlain(trimmed)
        val version = LyricsVersion(
            id = -1L,
            title = track.title,
            artist = track.artist,
            album = track.albumName,
            durationSeconds = track.durationMs?.div(1000.0),
            isSynced = parsed.any { it.startTimeMs != null },
            provider = LyricsProvider.LRCLIB,
            preview = trimmed.take(250),
            lineCount = parsed.size,
            characterCount = trimmed.length,
        )
        selections.remove(track)
        selections[track] = version to parsed
        while (selections.size > 24) selections.remove(selections.keys.first())
        if (parsed.isNotEmpty()) {
            workerScope.launch {
                diskCache?.put(
                    track.id,
                    CachedLyricsEntry(lines = parsed, source = LyricsSource.USER_EDITED, selectedVersion = version),
                )
            }
        }
        mutableState.value = mutableState.value.copy(
            trackId = track.id,
            loading = false,
            lines = parsed,
            error = if (parsed.isEmpty()) LyricsError.NOT_FOUND else null,
            source = LyricsSource.USER_EDITED,
            selectedVersion = version,
        )
    }

    private fun LyricsVersion.source() = when {
        id == -1L -> LyricsSource.USER_EDITED
        provider == LyricsProvider.YOULY_PLUS -> LyricsSource.YOULY_PLUS
        else -> LyricsSource.LRCLIB_VERSION
    }

    suspend fun flushCache() {
        diskCache?.flush()
    }

    suspend fun clearCache() {
        selections.clear()
        diskCache?.clear()
    }

    override fun close() {
        if (lifecycle.isClosed) return
        ++selectionGeneration
        lifecycle.close()
        mutableState.value = LyricsState()
    }
}
