/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class CachedLyricsEntry(
    val lines: List<LyricsLine>,
    val source: LyricsSource = LyricsSource.DEFAULT,
    val selectedVersion: LyricsVersion? = null,
)

/**
 * Bounded, atomic persistent lyrics cache for KMP/iOS backed by [MusicStore].
 * Stores full synced/word-timed timelines, user-selected versions, and user edits across restarts.
 */
class PersistentLyricsCache(
    private val store: MusicStore,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    scope: CoroutineScope? = null,
    private val persistDebounceMs: Long = DEFAULT_PERSIST_DEBOUNCE_MS,
) {
    private val mutex = Mutex()
    private val entries = LinkedHashMap<String, CachedLyricsEntry>()
    private val notFoundUntilMs = LinkedHashMap<String, Long>()
    private var debounceScope: CoroutineScope? = scope
    private var persistJob: Job? = null
    private var loaded = false
    private var dirty = false

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    internal fun attachScope(coroutineScope: CoroutineScope) {
        if (debounceScope == null) debounceScope = coroutineScope
    }

    suspend fun get(trackId: String): CachedLyricsEntry? = mutex.withLock {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return@withLock null
        ensureLoadedLocked()
        val entry = entries.remove(cleanId) ?: return@withLock null
        entries[cleanId] = entry
        entry
    }

    suspend fun isNotFoundCached(trackId: String, nowEpochMs: Long = currentEpochMillis()): Boolean = mutex.withLock {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return@withLock false
        ensureLoadedLocked()
        val expiresAt = notFoundUntilMs[cleanId] ?: return@withLock false
        if (expiresAt > nowEpochMs) {
            notFoundUntilMs.remove(cleanId)
            notFoundUntilMs[cleanId] = expiresAt
            true
        } else {
            notFoundUntilMs.remove(cleanId)
            dirty = true
            schedulePersistLocked()
            false
        }
    }

    suspend fun put(
        trackId: String,
        entry: CachedLyricsEntry,
    ) = mutex.withLock {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty() || entry.lines.isEmpty()) return@withLock
        ensureLoadedLocked()
        notFoundUntilMs.remove(cleanId)
        entries.remove(cleanId)
        entries[cleanId] = entry
        while (entries.size > maxEntries) {
            entries.remove(entries.keys.first())
        }
        dirty = true
        schedulePersistLocked()
    }

    suspend fun putNotFound(
        trackId: String,
        ttlMs: Long = DEFAULT_NEGATIVE_CACHE_TTL_MS,
        nowEpochMs: Long = currentEpochMillis(),
    ) = mutex.withLock {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty() || ttlMs <= 0L) return@withLock
        ensureLoadedLocked()
        if (cleanId in entries) return@withLock
        notFoundUntilMs.remove(cleanId)
        notFoundUntilMs[cleanId] = nowEpochMs + ttlMs
        while (notFoundUntilMs.size > MAX_NEGATIVE_ENTRIES) {
            notFoundUntilMs.remove(notFoundUntilMs.keys.first())
        }
        dirty = true
        schedulePersistLocked(nowEpochMs)
    }

    suspend fun remove(trackId: String) = mutex.withLock {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return@withLock
        ensureLoadedLocked()
        val removedPositive = entries.remove(cleanId) != null
        val removedNegative = notFoundUntilMs.remove(cleanId) != null
        if (removedPositive || removedNegative) {
            dirty = true
            schedulePersistLocked()
        }
    }

    suspend fun clear() = mutex.withLock {
        loaded = true
        entries.clear()
        notFoundUntilMs.clear()
        dirty = true
        persistJob?.cancel()
        persistJob = null
        persistLocked()
    }

    suspend fun size(): Int = mutex.withLock {
        ensureLoadedLocked()
        entries.size
    }

    suspend fun flush() = mutex.withLock {
        persistJob?.cancel()
        persistJob = null
        if (dirty) persistLocked()
    }

    private suspend fun schedulePersistLocked(nowEpochMs: Long = currentEpochMillis()) {
        val targetScope = debounceScope
        if (targetScope == null || persistDebounceMs <= 0L) {
            persistLocked(nowEpochMs)
            return
        }
        persistJob?.cancel()
        persistJob = targetScope.launch {
            try {
                delay(persistDebounceMs)
                mutex.withLock {
                    if (dirty) persistLocked()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep dirty flag so a subsequent edit or explicit flush retries.
            }
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = runCatching { store.read() }.getOrNull() ?: return
        val decoded = runCatching { decodePayload(raw) }.getOrNull() ?: return
        for ((trackId, entry) in decoded.entries) {
            entries.remove(trackId)
            entries[trackId] = entry
        }
        while (entries.size > maxEntries) {
            entries.remove(entries.keys.first())
        }
        val now = currentEpochMillis()
        for ((trackId, expiresAt) in decoded.notFound) {
            if (expiresAt > now && trackId !in entries) {
                notFoundUntilMs.remove(trackId)
                notFoundUntilMs[trackId] = expiresAt
            }
        }
        while (notFoundUntilMs.size > MAX_NEGATIVE_ENTRIES) {
            notFoundUntilMs.remove(notFoundUntilMs.keys.first())
        }
    }

    private suspend fun persistLocked(nowEpochMs: Long = currentEpochMillis()) {
        val expiredKeys = notFoundUntilMs.entries.filter { it.value <= nowEpochMs }.map { it.key }
        expiredKeys.forEach(notFoundUntilMs::remove)
        var encoded = encodePayload(entries, notFoundUntilMs)
        while (encoded.encodeToByteArray().size > MAX_CACHE_BYTES && entries.size > 1) {
            entries.remove(entries.keys.first())
            encoded = encodePayload(entries, notFoundUntilMs)
        }
        if (encoded.encodeToByteArray().size > MAX_CACHE_BYTES) return
        runCatching {
            store.write(encoded)
            dirty = false
        }
    }

    private data class DecodedPayload(
        val entries: List<Pair<String, CachedLyricsEntry>>,
        val notFound: List<Pair<String, Long>>,
    )

    private fun encodePayload(
        map: Map<String, CachedLyricsEntry>,
        negativeMap: Map<String, Long>,
    ): String =
        buildJsonObject {
            put("schema", SCHEMA_VERSION)
            put(
                "entries",
                buildJsonArray {
                    map.forEach { (trackId, entry) ->
                        add(
                            buildJsonObject {
                                put("trackId", trackId)
                                put("source", entry.source.name)
                                entry.selectedVersion?.let { put("selectedVersion", encodeVersion(it)) }
                                put(
                                    "lines",
                                    buildJsonArray {
                                        entry.lines.forEach { line ->
                                            add(encodeLine(line))
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
            if (negativeMap.isNotEmpty()) {
                put(
                    "notFound",
                    buildJsonArray {
                        negativeMap.forEach { (trackId, expiresAt) ->
                            add(
                                buildJsonObject {
                                    put("trackId", trackId)
                                    put("expiresAtEpochMs", expiresAt)
                                },
                            )
                        }
                    },
                )
            }
        }.toString()

    private fun encodeLine(line: LyricsLine): JsonObject =
        buildJsonObject {
            put("text", line.text)
            line.startTimeMs?.let { put("startTimeMs", it) }
            line.endTimeMs?.let { put("endTimeMs", it) }
            if (line.words.isNotEmpty()) {
                put(
                    "words",
                    buildJsonArray {
                        line.words.forEach { word ->
                            add(
                                buildJsonObject {
                                    put("text", word.text)
                                    put("startTimeMs", word.startTimeMs)
                                    put("endTimeMs", word.endTimeMs)
                                    if (word.background) put("background", true)
                                },
                            )
                        }
                    },
                )
            }
        }

    private fun encodeVersion(version: LyricsVersion): JsonObject =
        buildJsonObject {
            put("id", version.id)
            put("title", version.title)
            put("artist", version.artist)
            version.album?.let { put("album", it) }
            version.durationSeconds?.let { put("durationSeconds", it) }
            put("isSynced", version.isSynced)
            put("provider", version.provider.name)
            put("wordTimed", version.wordTimed)
            put("preview", version.preview)
            put("lineCount", version.lineCount)
            put("characterCount", version.characterCount)
        }

    private fun decodePayload(raw: String): DecodedPayload {
        val root = json.parseToJsonElement(raw) as? JsonObject ?: return DecodedPayload(emptyList(), emptyList())
        if (root.int("schema") != SCHEMA_VERSION) return DecodedPayload(emptyList(), emptyList())
        val array = root["entries"] as? JsonArray ?: JsonArray(emptyList())
        val parsedEntries = array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val trackId = obj.string("trackId")?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val sourceName = obj.string("source").orEmpty()
            val source = LyricsSource.entries.firstOrNull { it.name == sourceName } ?: LyricsSource.DEFAULT
            val version = (obj["selectedVersion"] as? JsonObject)?.let(::decodeVersion)
            val lines = decodeLines(obj["lines"])
            if (lines.isEmpty()) return@mapNotNull null
            trackId to CachedLyricsEntry(lines = lines, source = source, selectedVersion = version)
        }
        val parsedNotFound = (root["notFound"] as? JsonArray).orEmpty().mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val trackId = obj.string("trackId")?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val expiresAt = obj.long("expiresAtEpochMs") ?: return@mapNotNull null
            trackId to expiresAt
        }
        return DecodedPayload(parsedEntries, parsedNotFound)
    }

    private fun decodeLines(element: JsonElement?): List<LyricsLine> =
        (element as? JsonArray).orEmpty().mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val text = obj.string("text") ?: return@mapNotNull null
            val words =
                (obj["words"] as? JsonArray).orEmpty().mapNotNull { wordEl ->
                    val wObj = wordEl as? JsonObject ?: return@mapNotNull null
                    val wText = wObj.string("text") ?: return@mapNotNull null
                    val wStart = wObj.long("startTimeMs") ?: return@mapNotNull null
                    val wEnd = wObj.long("endTimeMs") ?: return@mapNotNull null
                    LyricsWord(
                        text = wText,
                        startTimeMs = wStart,
                        endTimeMs = wEnd,
                        background = wObj.bool("background") ?: false,
                    )
                }
            LyricsLine(
                startTimeMs = obj.long("startTimeMs"),
                text = text,
                endTimeMs = obj.long("endTimeMs"),
                words = words,
            )
        }

    private fun decodeVersion(obj: JsonObject): LyricsVersion? {
        val id = obj.long("id") ?: return null
        val title = obj.string("title") ?: return null
        val artist = obj.string("artist") ?: return null
        val providerName = obj.string("provider").orEmpty()
        val provider = LyricsProvider.entries.firstOrNull { it.name == providerName } ?: LyricsProvider.LRCLIB
        return LyricsVersion(
            id = id,
            title = title,
            artist = artist,
            album = obj.string("album"),
            durationSeconds = obj.double("durationSeconds"),
            isSynced = obj.bool("isSynced") ?: false,
            provider = provider,
            wordTimed = obj.bool("wordTimed") ?: false,
            preview = obj.string("preview").orEmpty(),
            lineCount = obj.int("lineCount") ?: 0,
            characterCount = obj.int("characterCount") ?: 0,
        )
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    companion object {
        const val DEFAULT_MAX_ENTRIES = 500
        const val DEFAULT_PERSIST_DEBOUNCE_MS = 5_000L
        const val DEFAULT_NEGATIVE_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        private const val MAX_NEGATIVE_ENTRIES = 256
        private const val SCHEMA_VERSION = 1
        private const val MAX_CACHE_BYTES = 8 * 1024 * 1024
        private val json = Json { ignoreUnknownKeys = true }
    }
}
