/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.lyrics

import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest

/** Persistent lyrics document cache contract keyed by stable track ID. */
interface LyricsDocumentCache {
    fun get(trackId: String): LyricsDocument?
    fun put(trackId: String, document: LyricsDocument)
    fun remove(trackId: String)
    fun clear()
    fun size(): Int
}

/**
 * Bounded, atomic per-track disk cache for desktop lyrics documents (PLAIN, LRC, TTML, QRC).
 * Uses one JSON file per track keyed by SHA-256 digest of the track ID so reads/writes are O(1)
 * and safe for arbitrary local paths or special characters in IDs. Zero reflection (Native Image safe).
 */
class JvmLyricsDiskCache(
    private val directory: Path,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val memoryEntries: Int = DEFAULT_MEMORY_ENTRIES,
) : LyricsDocumentCache {
    private val hotCache =
        object : LinkedHashMap<String, LyricsDocument>(memoryEntries.coerceAtLeast(1), 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsDocument>?): Boolean =
                size > memoryEntries
        }

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(memoryEntries > 0) { "memoryEntries must be positive" }
    }

    @Synchronized
    override fun get(trackId: String): LyricsDocument? {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return null
        hotCache[cleanId]?.let { return it }

        val file = cacheFile(cleanId)
        if (!Files.isRegularFile(file)) return null
        if (runCatching { Files.size(file) > MAX_ENTRY_BYTES }.getOrDefault(true)) return null

        val document =
            runCatching {
                val root = JSONObject(Files.readString(file, StandardCharsets.UTF_8))
                if (root.optInt("schema", 0) != SCHEMA_VERSION) return@runCatching null
                val providerId = root.optString("providerId").trim()
                val providerName = root.optString("providerName").trim()
                val text = root.optString("text")
                val formatName = root.optString("format").trim()
                if (providerId.isEmpty() || providerName.isEmpty() || text.isBlank()) return@runCatching null
                val format =
                    LyricsFormat.entries.firstOrNull { it.name == formatName }
                        ?: detectLyricsFormat(text)
                LyricsDocument(
                    providerId = providerId,
                    providerName = providerName,
                    text = text,
                    format = format,
                )
            }.getOrNull() ?: return null

        runCatching { Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis())) }
        hotCache[cleanId] = document
        return document
    }

    @Synchronized
    override fun put(
        trackId: String,
        document: LyricsDocument,
    ) {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty() || document.text.isBlank()) return

        val payload =
            JSONObject()
                .put("schema", SCHEMA_VERSION)
                .put("trackId", cleanId)
                .put("providerId", document.providerId)
                .put("providerName", document.providerName)
                .put("format", document.format.name)
                .put("text", document.text)
                .put("cachedAtMs", System.currentTimeMillis())
                .toString()

        if (payload.toByteArray(StandardCharsets.UTF_8).size > MAX_ENTRY_BYTES) return

        hotCache[cleanId] = document
        runCatching {
            Files.createDirectories(directory)
            val target = cacheFile(cleanId)
            val temporary = Files.createTempFile(directory, ".${target.fileName}.", ".tmp")
            try {
                Files.writeString(
                    temporary,
                    payload,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                )
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temporary)
            }
            evictIfNeeded()
        }
    }

    @Synchronized
    override fun remove(trackId: String) {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return
        hotCache.remove(cleanId)
        runCatching { Files.deleteIfExists(cacheFile(cleanId)) }
    }

    @Synchronized
    override fun clear() {
        hotCache.clear()
        if (!Files.isDirectory(directory)) return
        runCatching {
            Files.list(directory).use { stream ->
                stream
                    .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                    .forEach { file -> runCatching { Files.deleteIfExists(file) } }
            }
        }
    }

    @Synchronized
    override fun size(): Int {
        if (!Files.isDirectory(directory)) return 0
        return runCatching {
            Files.list(directory).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.count().toInt()
            }
        }.getOrDefault(0)
    }

    private fun evictIfNeeded() {
        if (!Files.isDirectory(directory)) return
        val files =
            runCatching {
                Files.list(directory).use { stream ->
                    stream
                        .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                        .toList()
                }
            }.getOrDefault(emptyList())
        if (files.size <= maxEntries) return
        val excess = files.size - maxEntries
        files
            .sortedBy { file -> runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(0L) }
            .take(excess)
            .forEach { file -> runCatching { Files.deleteIfExists(file) } }
    }

    private fun cacheFile(trackId: String): Path = directory.resolve("${digest(trackId)}.json")

    private fun digest(trackId: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(trackId.toByteArray(StandardCharsets.UTF_8))
            .take(16)
            .joinToString("") { byte -> "%02x".format(byte) }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 1_000
        const val DEFAULT_MEMORY_ENTRIES = 64
        private const val SCHEMA_VERSION = 1
        private const val MAX_ENTRY_BYTES = 2 * 1024 * 1024
    }
}
