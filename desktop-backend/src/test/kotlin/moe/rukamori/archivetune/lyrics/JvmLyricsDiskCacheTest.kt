/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.lyrics

import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JvmLyricsDiskCacheTest {
    @Test
    fun `persists and reloads lyrics documents across cache instances`() {
        val dir = Files.createTempDirectory("archivetune-lyrics-cache-")
        val cache = JvmLyricsDiskCache(dir)
        val doc =
            LyricsDocument(
                providerId = "betterlyrics",
                providerName = "BetterLyrics",
                text = "[00:01.00]Hello world\n[00:04.50]Second line",
                format = LyricsFormat.LRC,
            )

        cache.put("video-123", doc)
        assertEquals(1, cache.size())

        val reopened = JvmLyricsDiskCache(dir)
        assertEquals(doc, reopened.get("video-123"))
    }

    @Test
    fun `handles special characters in local track ids and preserves TTML`() {
        val dir = Files.createTempDirectory("archivetune-lyrics-cache-special-")
        val cache = JvmLyricsDiskCache(dir)
        val localId = "local:C:\\Users\\Mint\\Music\\Artist - Song (2026).flac"
        val ttml =
            LyricsDocument(
                providerId = "youlyplus",
                providerName = "YouLyPlus",
                text = "<tt><body><div><p begin=\"00:01.000\" end=\"00:03.000\">Word synced</p></div></body></tt>",
                format = LyricsFormat.TTML,
            )

        cache.put(localId, ttml)
        assertEquals(ttml, JvmLyricsDiskCache(dir).get(localId))
    }

    @Test
    fun `evicts oldest entries when maxEntries is exceeded`() {
        val dir = Files.createTempDirectory("archivetune-lyrics-cache-lru-")
        val cache = JvmLyricsDiskCache(dir, maxEntries = 2, memoryEntries = 1)
        val doc1 = LyricsDocument("lrclib", "LRCLIB", "First", LyricsFormat.PLAIN)
        val doc2 = LyricsDocument("lrclib", "LRCLIB", "Second", LyricsFormat.PLAIN)
        val doc3 = LyricsDocument("lrclib", "LRCLIB", "Third", LyricsFormat.PLAIN)

        cache.put("track-1", doc1)
        Files.list(dir).use { s -> s.forEach { Files.setLastModifiedTime(it, FileTime.fromMillis(1_000L)) } }
        cache.put("track-2", doc2)
        cache.put("track-3", doc3)

        val reopened = JvmLyricsDiskCache(dir, maxEntries = 2)
        assertEquals(2, reopened.size())
        assertNull(reopened.get("track-1"))
        assertEquals(doc2, reopened.get("track-2"))
        assertEquals(doc3, reopened.get("track-3"))
    }

    @Test
    fun `remove and clear delete cached files and ignore corrupt json`() {
        val dir = Files.createTempDirectory("archivetune-lyrics-cache-clear-")
        val cache = JvmLyricsDiskCache(dir)
        val doc = LyricsDocument("lrclib", "LRCLIB", "Cached line", LyricsFormat.PLAIN)

        cache.put("a", doc)
        cache.put("b", doc)
        assertEquals(2, cache.size())

        cache.remove("a")
        assertNull(JvmLyricsDiskCache(dir).get("a"))
        assertEquals(1, cache.size())

        Files.writeString(dir.resolve("corrupt.json"), "{not-valid-json")
        assertNull(cache.get("nonexistent"))

        cache.clear()
        assertEquals(0, cache.size())
        assertNull(JvmLyricsDiskCache(dir).get("b"))
    }
}
