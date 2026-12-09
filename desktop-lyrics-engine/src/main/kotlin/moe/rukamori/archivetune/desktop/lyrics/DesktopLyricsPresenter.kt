package moe.rukamori.archivetune.desktop.lyrics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.chords.ChordRequest
import moe.rukamori.archivetune.chords.ChordTrack
import moe.rukamori.archivetune.chords.ChordUnavailableException
import moe.rukamori.archivetune.chords.SongsterrChordClient
import moe.rukamori.archivetune.lyrics.JvmLyricsClient
import moe.rukamori.archivetune.lyrics.LyricsDocument
import moe.rukamori.archivetune.lyrics.LyricsDocumentCache
import moe.rukamori.archivetune.lyrics.LyricsMatchQuality
import moe.rukamori.archivetune.lyrics.LyricsProviderSearchResult
import moe.rukamori.archivetune.lyrics.LyricsProviderSearchStatus
import moe.rukamori.archivetune.lyrics.LyricsRequest
import moe.rukamori.archivetune.playback.api.PlaybackController
import moe.rukamori.archivetune.playback.api.PlaybackItem
import moe.rukamori.archivetune.playback.api.PlaybackSnapshot

sealed interface DesktopLyricsState {
    data object Idle : DesktopLyricsState
    data class Loading(val itemId: String) : DesktopLyricsState
    data class Ready(
        val itemId: String,
        val providerName: String,
        val timeline: LyricsTimeline,
        val activeLineIndex: Int,
    ) : DesktopLyricsState
    data class Empty(val itemId: String, val message: String = "No lyrics found for this track") : DesktopLyricsState
    data class Error(val itemId: String, val message: String) : DesktopLyricsState
}

sealed interface DesktopChordState {
    data object Idle : DesktopChordState
    data class Loading(val itemId: String) : DesktopChordState
    data class Ready(val itemId: String, val track: ChordTrack) : DesktopChordState
    data class Empty(val itemId: String, val message: String = "No chords found for this track") : DesktopChordState
    data class Error(val itemId: String, val message: String = "Chords could not be loaded") : DesktopChordState
}

data class DesktopLyricsSearchState(
    val itemId: String? = null,
    val request: LyricsRequest? = null,
    val searching: Boolean = false,
    val results: List<LyricsProviderSearchResult> = emptyList(),
    val message: String? = null,
)

sealed interface DesktopLyricsTranslationState {
    data object Idle : DesktopLyricsTranslationState
    data class Loading(val itemId: String, val targetLanguage: String) : DesktopLyricsTranslationState
    data class Ready(val itemId: String, val targetLanguage: String, val lines: List<String>) : DesktopLyricsTranslationState
    data class Error(val itemId: String, val message: String) : DesktopLyricsTranslationState
}

sealed interface DesktopLyricsAlignmentState {
    data object Idle : DesktopLyricsAlignmentState
    data class Aligning(val itemId: String) : DesktopLyricsAlignmentState
    data class Ready(val itemId: String) : DesktopLyricsAlignmentState
    data class Error(val itemId: String, val message: String) : DesktopLyricsAlignmentState
}

/**
 * Bridges the real playback StateFlow to JvmLyricsClient. collectLatest cancels a pending provider
 * request immediately when the track changes. Cache entries are documents from real providers only.
 */
class DesktopLyricsPresenter(
    private val playback: PlaybackController,
    lyricsClient: JvmLyricsClient,
    private val scope: CoroutineScope,
    cacheSize: Int = 24,
    initiallyActive: Boolean = true,
    private val chordClient: SongsterrChordClient = SongsterrChordClient(),
    private val localChordAnalyzer: (suspend (PlaybackItem, ChordRequest) -> Result<ChordTrack>)? = null,
    private val lyricsTranslator: DesktopLyricsTranslator? = null,
    private val translationTargetLanguage: () -> String = { "en" },
    private val lyricsAligner: (suspend (PlaybackItem, List<String>) -> Result<LyricsTimeline>)? = null,
    private val externalPlaybackState: StateFlow<PlaybackSnapshot?> = MutableStateFlow(null),
    private val diskCache: LyricsDocumentCache? = null,
    private val cachedAlignedTimelineLookup: ((PlaybackItem, List<String>) -> LyricsTimeline?)? = null,
    private val diskCacheDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AutoCloseable {
    val canTranslate: Boolean get() = lyricsTranslator != null
    val canAlign: Boolean get() = lyricsAligner != null
    @Volatile private var lyricsClient: JvmLyricsClient = lyricsClient

    private val cache = object : LinkedHashMap<String, LyricsDocument>(cacheSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsDocument>?) = size > cacheSize
    }
    private val _state = MutableStateFlow<DesktopLyricsState>(DesktopLyricsState.Idle)
    val state: StateFlow<DesktopLyricsState> = _state.asStateFlow()
    private val _searchState = MutableStateFlow(DesktopLyricsSearchState())
    val searchState: StateFlow<DesktopLyricsSearchState> = _searchState.asStateFlow()
    private val _translationState = MutableStateFlow<DesktopLyricsTranslationState>(DesktopLyricsTranslationState.Idle)
    val translationState: StateFlow<DesktopLyricsTranslationState> = _translationState.asStateFlow()
    private val _alignmentState = MutableStateFlow<DesktopLyricsAlignmentState>(DesktopLyricsAlignmentState.Idle)
    val alignmentState: StateFlow<DesktopLyricsAlignmentState> = _alignmentState.asStateFlow()
    private val chordCache = object : LinkedHashMap<String, ChordTrack>(cacheSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ChordTrack>?) = size > cacheSize
    }
    private val _chordState = MutableStateFlow<DesktopChordState>(DesktopChordState.Idle)
    val chordState: StateFlow<DesktopChordState> = _chordState.asStateFlow()
    private val _effectivePlaybackState = MutableStateFlow(externalPlaybackState.value ?: playback.state.value)
    /** Exposed for the desktop surface to render artwork and playback-aware chrome. */
    val playbackState: StateFlow<PlaybackSnapshot> = _effectivePlaybackState.asStateFlow()
    private val _positionMs = MutableStateFlow(_effectivePlaybackState.value.positionMs)
    /** Hot position stream for the SpicyLyrics-style animator (per-frame consumer). */
    val positionMsFlow: StateFlow<Long> = _positionMs.asStateFlow()
    private var searchJob: Job? = null
    private var chordJob: Job? = null
    private var translationJob: Job? = null
    private var alignmentJob: Job? = null
    private var selectedDocument: LyricsDocument? = null
    private val loadGeneration = AtomicLong()
    private val chordGeneration = AtomicLong()
    private val translationGeneration = AtomicLong()
    private val alignmentGeneration = AtomicLong()
    private val active = MutableStateFlow(initiallyActive)
    private fun currentPlaybackSnapshot(): PlaybackSnapshot = externalPlaybackState.value ?: playback.state.value
    private val itemJob: Job = scope.launch {
        val effectiveItems = combine(playback.state, externalPlaybackState) { local, remote ->
            (remote ?: local).currentItem
        }.distinctUntilChanged()
        active.combine(effectiveItems) { isActive, item -> isActive to item }
            .collectLatest { (isActive, item) ->
                if (!isActive) {
                    loadGeneration.incrementAndGet()
                    searchJob?.cancel()
                    chordJob?.cancel()
                    chordGeneration.incrementAndGet()
                    cancelTranslation()
                    cancelAlignment()
                    if (_chordState.value is DesktopChordState.Loading) _chordState.value = DesktopChordState.Idle
                    return@collectLatest
                }
                if (item == null) {
                    loadGeneration.incrementAndGet()
                    chordGeneration.incrementAndGet()
                    searchJob?.cancel()
                    chordJob?.cancel()
                    cancelTranslation()
                    cancelAlignment()
                    selectedDocument = null
                    _state.value = DesktopLyricsState.Idle
                    _searchState.value = DesktopLyricsSearchState()
                    _chordState.value = DesktopChordState.Idle
                    return@collectLatest
                }
                if (item.metadata.isPodcast) {
                    loadGeneration.incrementAndGet()
                    chordGeneration.incrementAndGet()
                    searchJob?.cancel()
                    chordJob?.cancel()
                    cancelTranslation()
                    cancelAlignment()
                    selectedDocument = null
                    _state.value = DesktopLyricsState.Idle
                    _searchState.value = DesktopLyricsSearchState(item.metadata.id)
                    _chordState.value = DesktopChordState.Idle
                    return@collectLatest
                }
                val previousItemId = _searchState.value.itemId
                if (previousItemId != item.metadata.id) {
                    chordGeneration.incrementAndGet()
                    chordJob?.cancel()
                    _chordState.value = DesktopChordState.Idle
                }
                searchJob?.cancel()
                cancelTranslation()
                cancelAlignment()
                selectedDocument = null
                _searchState.value = DesktopLyricsSearchState(item.metadata.id, item.toLyricsRequestOrNull())
                load(item, _positionMs.value, loadGeneration.incrementAndGet())
            }
    }
    private val positionJob: Job = scope.launch {
        combine(
            playback.state,
            externalPlaybackState,
            active,
        ) { local, remote, isActive ->
            Triple(remote ?: local, remote != null, isActive)
        }.collectLatest { (snapshot, isRemote, isActive) ->
            _effectivePlaybackState.value = snapshot
            val basePositionMs = snapshot.positionMs.coerceAtLeast(0L)
            _positionMs.value = basePositionMs
            if (isRemote && isActive && snapshot.isPlaying) {
                val baseWallMs = System.currentTimeMillis()
                val durationMs = snapshot.durationMs.coerceAtLeast(0L)
                while (true) {
                    delay(250L)
                    val elapsed = (System.currentTimeMillis() - baseWallMs).coerceAtLeast(0L)
                    val estimated = basePositionMs + elapsed
                    _positionMs.value = if (durationMs > 0L) estimated.coerceIn(0L, durationMs) else estimated
                }
            }
        }
    }

    private suspend fun load(
        item: PlaybackItem,
        positionMs: Long,
        generation: Long,
        bypassCache: Boolean = false,
    ) {
        val id = item.metadata.id
        if (generation != loadGeneration.get()) return
        _state.value = DesktopLyricsState.Loading(id)
        val request = item.toLyricsRequestOrNull()
        if (request == null) {
            if (generation == loadGeneration.get()) _state.value = DesktopLyricsState.Empty(id, "Lyrics need a song title and artist metadata")
            return
        }
        if (!bypassCache) {
            val cached =
                synchronized(cache) { cache[id] }
                    ?: diskCache?.let { store ->
                        withContext(diskCacheDispatcher) { store.get(id) }
                    }?.also { fromDisk ->
                        synchronized(cache) { cache[id] = fromDisk }
                    }
            if (cached != null) {
                if (generation != loadGeneration.get()) return
                if (showDocument(id, cached, positionMs) && !cached.synchronized) {
                    restoreCachedAlignmentIfPresent(item, generation)
                }
                return
            }
        }

        val results = try {
            lyricsClient.searchLyricsWithQualityGate(request)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            if (generation == loadGeneration.get()) {
                _state.value = DesktopLyricsState.Error(id, "Lyrics providers could not be reached")
            }
            return
        }
        if (generation != loadGeneration.get()) return
        _searchState.value = _searchState.value.copy(
            searching = false,
            results = results,
            message = if (results.none { it.document != null }) "No provider found lyrics for this search" else null,
        )
        val aiIds = lyricsClient.providers.filter { it.aiFallbackOnly }.mapTo(hashSetOf()) { it.id }
        val renderable = results.filter { res ->
            res.document?.let { LyricsTimelineParser.parse(it).lines.isNotEmpty() } == true
        }
        val bestResult =
            renderable.firstOrNull {
                it.providerId !in aiIds &&
                    (it.quality == LyricsMatchQuality.HIGH || it.quality == LyricsMatchQuality.MEDIUM || it.quality == null)
            }
                ?: renderable.firstOrNull { it.providerId in aiIds }
                ?: renderable.firstOrNull()
        val document = bestResult?.document
        if (document != null) {
            synchronized(cache) { cache[id] = document }
            diskCache?.let { store ->
                withContext(diskCacheDispatcher) { store.put(id, document) }
            }
            if (generation != loadGeneration.get()) return
            if (showDocument(id, document, positionMs)) {
                val restoredAligned = !document.synchronized && restoreCachedAlignmentIfPresent(item, generation)
                if (!restoredAligned && bestResult.providerId in aiIds && !document.synchronized && canAlign) {
                    alignCurrentLyrics()
                }
            }
        } else if (results.any { it.document != null }) {
            _state.value = DesktopLyricsState.Error(id, "Lyrics were returned but could not be rendered")
        } else if (results.any { it.status == LyricsProviderSearchStatus.FAILED || it.status == LyricsProviderSearchStatus.TIMED_OUT }) {
            _state.value = DesktopLyricsState.Error(id, "Lyrics providers could not be reached")
        } else {
            _state.value = DesktopLyricsState.Empty(id)
        }
    }

    private suspend fun restoreCachedAlignmentIfPresent(
        item: PlaybackItem,
        generation: Long,
    ): Boolean {
        val lookup = cachedAlignedTimelineLookup ?: return false
        val current = _state.value as? DesktopLyricsState.Ready ?: return false
        if (current.itemId != item.metadata.id) return false
        val sourceLines = current.timeline.lines
        if (sourceLines.isEmpty()) return false
        val aligned =
            withContext(diskCacheDispatcher) {
                runCatching { lookup(item, sourceLines.map(TimedLyricLine::text)) }.getOrNull()
            } ?: return false
        if (generation != loadGeneration.get() || currentPlaybackSnapshot().currentItem?.metadata?.id != current.itemId) {
            return false
        }
        val mergedLines =
            aligned.lines.mapIndexed { idx, line ->
                val original = sourceLines.getOrNull(idx)
                line.copy(
                    translation = line.translation ?: original?.translation,
                    romanization = line.romanization ?: original?.romanization,
                )
            }
        val mergedTimeline = LyricsTimeline(lines = mergedLines, synchronized = true)
        val baseProvider = current.providerName.removeSuffix(" · Aligned")
        _state.value = DesktopLyricsState.Ready(
            itemId = current.itemId,
            providerName = "$baseProvider · Aligned",
            timeline = mergedTimeline,
            activeLineIndex = mergedTimeline.activeLineIndex(_positionMs.value),
        )
        _alignmentState.value = DesktopLyricsAlignmentState.Ready(current.itemId)
        return true
    }

    private fun showDocument(itemId: String, document: LyricsDocument, positionMs: Long): Boolean {
        val timeline = LyricsTimelineParser.parse(document)
        selectedDocument = document
        _state.value = if (timeline.lines.isEmpty()) {
            DesktopLyricsState.Error(itemId, "${document.providerName} returned lyrics that could not be rendered")
        } else {
            DesktopLyricsState.Ready(
                itemId = itemId,
                providerName = document.providerName,
                timeline = timeline,
                activeLineIndex = timeline.activeLineIndex(positionMs),
            )
        }
        return timeline.lines.isNotEmpty()
    }

    /** Re-runs provider lookup for the current item, bypassing any cached entry for that track. */
    fun retry() {
        if (!active.value) return
        val item = currentPlaybackSnapshot().currentItem ?: return
        synchronized(cache) { cache.remove(item.metadata.id) }
        val generation = loadGeneration.incrementAndGet()
        scope.launch {
            diskCache?.let { store ->
                withContext(diskCacheDispatcher) { store.remove(item.metadata.id) }
            }
            load(item, _positionMs.value, generation, bypassCache = true)
        }
    }

    /** Clears both in-memory and persistent disk-cached lyrics documents. */
    fun clearCache() {
        synchronized(cache) { cache.clear() }
        diskCache?.clear()
    }

    /** Replaces the provider set after settings or secure credentials change, then reloads lyrics. */
    fun updateLyricsClient(client: JvmLyricsClient) {
        if (client === lyricsClient) return
        lyricsClient = client
        synchronized(cache) { cache.clear() }
        searchJob?.cancel()
        searchJob = null
        cancelTranslation()
        cancelAlignment()
        retry()
    }

    /**
     * Chords are intentionally lazy: opening lyrics does not touch Songsterr. The first chord-button
     * press resolves the current track, then the result is cached for the presenter lifetime.
     */
    fun loadChords() {
        if (!active.value) return
        val snapshot = currentPlaybackSnapshot()
        val item = snapshot.currentItem ?: return
        if (item.metadata.isPodcast) return
        val itemId = item.metadata.id
        synchronized(chordCache) { chordCache[itemId] }?.let { cached ->
            _chordState.value = DesktopChordState.Ready(itemId, cached)
            return
        }
        if ((_chordState.value as? DesktopChordState.Loading)?.itemId == itemId) return
        val request = item.toChordRequestOrNull(snapshot.durationMs)
        if (request == null) {
            _chordState.value = DesktopChordState.Empty(itemId, "Chords need a song title and artist metadata")
            return
        }
        val generation = chordGeneration.incrementAndGet()
        chordJob?.cancel()
        _chordState.value = DesktopChordState.Loading(itemId)
        chordJob = scope.launch {
            // Human-authored Songsterr labels remain the best source. If they are absent, prefer
            // the local whole-mix neural recognizer before the older per-tab-note heuristic.
            val authored = chordClient.getChords(request, allowDerived = false)
            if (generation != chordGeneration.get() || currentPlaybackSnapshot().currentItem?.metadata?.id != itemId) return@launch
            val result =
                authored.getOrNull()?.let(Result.Companion::success)
                    ?: localChordAnalyzer
                        ?.invoke(item, request)
                        ?.takeIf { it.isSuccess }
                    ?: chordClient.getChords(request, allowDerived = true)
            if (generation != chordGeneration.get() || currentPlaybackSnapshot().currentItem?.metadata?.id != itemId) return@launch
            result.fold(
                onSuccess = { track ->
                    synchronized(chordCache) { chordCache[itemId] = track }
                    _chordState.value = DesktopChordState.Ready(itemId, track)
                },
                onFailure = { failure ->
                    _chordState.value =
                        if (failure is ChordUnavailableException) {
                            DesktopChordState.Empty(itemId, failure.message ?: "No usable Songsterr chords were found")
                        } else {
                            DesktopChordState.Error(itemId, "Songsterr could not be reached")
                        }
                },
            )
        }
    }

    /** Replaces the current chord result with ArchiveTune's local neural analysis on demand. */
    fun loadChordsFromLocalModel() {
        if (!active.value) return
        val analyzer = localChordAnalyzer ?: return
        val snapshot = currentPlaybackSnapshot()
        val item = snapshot.currentItem ?: return
        if (item.metadata.isPodcast) return
        val itemId = item.metadata.id
        val request = item.toChordRequestOrNull(snapshot.durationMs)
        if (request == null) {
            _chordState.value = DesktopChordState.Empty(itemId, "Chords need a song title and artist metadata")
            return
        }

        val generation = chordGeneration.incrementAndGet()
        chordJob?.cancel()
        _chordState.value = DesktopChordState.Loading(itemId)
        chordJob = scope.launch {
            val result = analyzer(item, request)
            if (generation != chordGeneration.get() || currentPlaybackSnapshot().currentItem?.metadata?.id != itemId) return@launch
            result.fold(
                onSuccess = { track ->
                    synchronized(chordCache) { chordCache[itemId] = track }
                    _chordState.value = DesktopChordState.Ready(itemId, track)
                },
                onFailure = { failure ->
                    _chordState.value = DesktopChordState.Error(
                        itemId,
                        failure.message?.takeIf(String::isNotBlank) ?: "Local chord model could not analyze this track",
                    )
                },
            )
        }
    }

    fun search(request: LyricsRequest) {
        if (!active.value) return
        val item = currentPlaybackSnapshot().currentItem ?: return
        val itemId = item.metadata.id
        searchJob?.cancel()
        val pending = lyricsClient.providers.map {
            LyricsProviderSearchResult(it.id, it.name, LyricsProviderSearchStatus.SEARCHING)
        }
        _searchState.value = DesktopLyricsSearchState(itemId, request, searching = true, results = pending)
        searchJob = scope.launch {
            supervisorScope {
                lyricsClient.providers.mapIndexed { index, provider ->
                    launch {
                        val result = try {
                            lyricsClient.searchLyrics(request, listOf(provider.id)).single()
                        } catch (cancellation: CancellationException) {
                            // A new track or a closed presenter cancels this whole search job.
                            // Do not turn cancellation into a synthetic provider failure and keep
                            // mutating the UI after the caller has moved on.
                            throw cancellation
                        } catch (_: Exception) {
                            LyricsProviderSearchResult(provider.id, provider.name, LyricsProviderSearchStatus.FAILED)
                        }
                        if (currentPlaybackSnapshot().currentItem?.metadata?.id == itemId) {
                            val current = _searchState.value
                            val updated = current.results.toMutableList().also { if (index in it.indices) it[index] = result }
                            _searchState.value = current.copy(results = updated)
                        }
                    }
                }.joinAll()
            }
            if (currentPlaybackSnapshot().currentItem?.metadata?.id == itemId) {
                val current = _searchState.value
                _searchState.value = current.copy(
                    searching = false,
                    message = if (current.results.none { it.document != null }) "No provider found lyrics for this search" else null,
                )
            }
        }
    }

    /** Runs a single on-demand provider (such as Web Search + AI) whenever the user selects it. */
    fun runProviderOnDemand(providerId: String) {
        if (!active.value) return
        val item = currentPlaybackSnapshot().currentItem ?: return
        val itemId = item.metadata.id
        val request = _searchState.value.request ?: item.toLyricsRequestOrNull() ?: return
        val provider = lyricsClient.providers.firstOrNull { it.id == providerId } ?: return
        searchJob?.cancel()

        val initialResults = _searchState.value.results.toMutableList()
        val existingIndex = initialResults.indexOfFirst { it.providerId == providerId }
        val searchingEntry = LyricsProviderSearchResult(provider.id, provider.name, LyricsProviderSearchStatus.SEARCHING)
        if (existingIndex >= 0) {
            initialResults[existingIndex] = searchingEntry
        } else {
            initialResults += searchingEntry
        }
        _searchState.value = _searchState.value.copy(itemId = itemId, request = request, results = initialResults, message = null)

        searchJob = scope.launch {
            val result = try {
                lyricsClient.searchLyrics(request, listOf(providerId)).single()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                LyricsProviderSearchResult(
                    provider.id,
                    provider.name,
                    LyricsProviderSearchStatus.FAILED,
                    failureMessage = failure.message?.takeIf(String::isNotBlank),
                )
            }
            if (currentPlaybackSnapshot().currentItem?.metadata?.id != itemId) return@launch
            val current = _searchState.value
            val updated = current.results.toMutableList()
            val idx = updated.indexOfFirst { it.providerId == providerId }
            if (idx >= 0) updated[idx] = result else updated += result
            _searchState.value = current.copy(results = updated)
            if (result.document != null) {
                if (select(result) && result.providerId == providerId && !result.document!!.synchronized && canAlign) {
                    alignCurrentLyrics()
                }
            }
        }
    }

    fun select(result: LyricsProviderSearchResult): Boolean {
        if (!active.value) return false
        val item = currentPlaybackSnapshot().currentItem ?: return false
        val document = result.document ?: return false
        loadGeneration.incrementAndGet()
        cancelTranslation()
        cancelAlignment()
        val rendered = showDocument(item.metadata.id, document, _positionMs.value)
        if (rendered) {
            synchronized(cache) { cache[item.metadata.id] = document }
            diskCache?.let { store ->
                scope.launch(diskCacheDispatcher) { store.put(item.metadata.id, document) }
            }
        }
        return rendered
    }

    /** Starts a user-requested translation for the lyrics currently displayed. */
    fun translateCurrentLyrics() {
        if (!active.value) return
        val translator = lyricsTranslator ?: return
        val current = _state.value as? DesktopLyricsState.Ready ?: return
        val document = selectedDocument ?: return
        val language = translationTargetLanguage().trim().ifBlank { "en" }
        if ((_translationState.value as? DesktopLyricsTranslationState.Ready)?.let {
                it.itemId == current.itemId && it.targetLanguage.equals(language, ignoreCase = true)
            } == true
        ) return

        translationJob?.cancel()
        val generation = translationGeneration.incrementAndGet()
        _translationState.value = DesktopLyricsTranslationState.Loading(current.itemId, language)
        translationJob = scope.launch {
            try {
                val translated = translator.translate(
                    itemId = current.itemId,
                    document = document,
                    sourceLines = current.timeline.lines.map(TimedLyricLine::text),
                    targetLanguage = language,
                )
                if (generation != translationGeneration.get() || currentPlaybackSnapshot().currentItem?.metadata?.id != current.itemId) return@launch
                if (translated.size != current.timeline.lines.size || translated.any(String::isBlank)) {
                    error("Translation service returned an incomplete translation")
                }
                _translationState.value = DesktopLyricsTranslationState.Ready(current.itemId, language, translated)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                if (generation == translationGeneration.get() && currentPlaybackSnapshot().currentItem?.metadata?.id == current.itemId) {
                    _translationState.value = DesktopLyricsTranslationState.Error(
                        current.itemId,
                        failure.message?.takeIf(String::isNotBlank) ?: "Lyrics could not be translated",
                    )
                }
            }
        }
    }

    fun cancelTranslation() {
        translationGeneration.incrementAndGet()
        translationJob?.cancel()
        translationJob = null
        _translationState.value = DesktopLyricsTranslationState.Idle
    }

    /**
     * Runs local forced alignment (`zipa-small` + `renikud` / `espeak-ng`) on the currently
     * displayed lyric lines to produce word-by-word synced karaoke timing.
     */
    fun alignCurrentLyrics() {
        if (!active.value) return
        val aligner = lyricsAligner ?: return
        val snapshot = currentPlaybackSnapshot()
        val item = snapshot.currentItem ?: return
        if (item.metadata.isPodcast) return
        val current = _state.value as? DesktopLyricsState.Ready ?: return
        if (current.itemId != item.metadata.id) return
        val sourceLines = current.timeline.lines
        if (sourceLines.isEmpty()) return
        if ((_alignmentState.value as? DesktopLyricsAlignmentState.Aligning)?.itemId == current.itemId) return

        alignmentJob?.cancel()
        val generation = alignmentGeneration.incrementAndGet()
        _alignmentState.value = DesktopLyricsAlignmentState.Aligning(current.itemId)
        alignmentJob = scope.launch {
            val result = try {
                aligner(item, sourceLines.map(TimedLyricLine::text))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            if (generation != alignmentGeneration.get() || currentPlaybackSnapshot().currentItem?.metadata?.id != current.itemId) {
                return@launch
            }
            result.fold(
                onSuccess = { aligned ->
                    val mergedLines =
                        aligned.lines.mapIndexed { idx, line ->
                            val original = sourceLines.getOrNull(idx)
                            line.copy(
                                translation = line.translation ?: original?.translation,
                                romanization = line.romanization ?: original?.romanization,
                            )
                        }
                    val mergedTimeline = LyricsTimeline(lines = mergedLines, synchronized = true)
                    val baseProvider = current.providerName.removeSuffix(" · Aligned")
                    _state.value = DesktopLyricsState.Ready(
                        itemId = current.itemId,
                        providerName = "$baseProvider · Aligned",
                        timeline = mergedTimeline,
                        activeLineIndex = mergedTimeline.activeLineIndex(_positionMs.value),
                    )
                    _alignmentState.value = DesktopLyricsAlignmentState.Ready(current.itemId)
                },
                onFailure = { failure ->
                    _alignmentState.value = DesktopLyricsAlignmentState.Error(
                        current.itemId,
                        failure.message?.takeIf(String::isNotBlank) ?: "Lyrics could not be aligned",
                    )
                },
            )
        }
    }

    fun cancelAlignment() {
        alignmentGeneration.incrementAndGet()
        alignmentJob?.cancel()
        alignmentJob = null
        _alignmentState.value = DesktopLyricsAlignmentState.Idle
    }

    /** Seeks the current track to a timed lyric line. Unsynchronised lines are intentionally inert. */
    fun seekToLine(index: Int) {
        val ready = _state.value as? DesktopLyricsState.Ready ?: return
        val position = ready.timeline.lines.getOrNull(index)?.startTimeMs ?: return
        scope.launch { playback.seekTo(position) }
    }

    /** Public helper used by the SpicyLyrics-style pane: seek to an arbitrary position in ms. */
    fun seekToMs(positionMs: Long) {
        if (positionMs < 0L) return
        scope.launch { playback.seekTo(positionMs) }
    }

    /**
     * Provider lookup is expensive and opens several HTTP engines. The desktop shell keeps the
     * presenter alive for the full process lifetime, so only do network work while lyrics are
     * actually visible. Re-activating immediately refreshes the current track through the flow
     * above (and serves it from the presenter cache when available).
     */
    fun setActive(isActive: Boolean) {
        active.value = isActive
    }

    override fun close() {
        searchJob?.cancel()
        chordJob?.cancel()
        cancelTranslation()
        cancelAlignment()
        itemJob.cancel()
        positionJob.cancel()
    }
}

private fun PlaybackItem.toLyricsRequestOrNull(): LyricsRequest? {
    val title = metadata.title.trim().ifEmpty { metadata.extras["searchTitle"].orEmpty().trim() }
    val artist =
        sequenceOf(
            metadata.artistText,
            metadata.extras["searchArtist"].orEmpty(),
            metadata.extras["albumArtist"].orEmpty(),
            metadata.extras["artist"].orEmpty(),
        ).map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
    if (title.isEmpty() || artist.isEmpty()) return null
    return LyricsRequest(
    title = title,
    artist = artist,
    album = metadata.album?.title,
    durationSeconds = metadata.durationHintMs?.div(1_000L)?.toInt() ?: -1,
    videoId = metadata.extras["videoId"] ?: metadata.id,
)
}

private fun PlaybackItem.toChordRequestOrNull(playbackDurationMs: Long): ChordRequest? {
    val title = metadata.title.trim().ifEmpty { metadata.extras["searchTitle"].orEmpty().trim() }
    val artist =
        sequenceOf(
            metadata.artistText,
            metadata.extras["searchArtist"].orEmpty(),
            metadata.extras["albumArtist"].orEmpty(),
            metadata.extras["artist"].orEmpty(),
        ).map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
    if (title.isEmpty() || artist.isEmpty()) return null
    return ChordRequest(
        title = title,
        artist = artist,
        durationMs = playbackDurationMs.takeIf { it > 0L } ?: metadata.durationHintMs,
        videoId = metadata.extras["videoId"] ?: metadata.id,
    )
}
