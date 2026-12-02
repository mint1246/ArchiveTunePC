package moe.rukamori.archivetune.desktop.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import moe.rukamori.archivetune.desktop.social.SocialDevicePlaybackState
import moe.rukamori.archivetune.playback.api.PlaybackArtist
import moe.rukamori.archivetune.playback.api.PlaybackItem
import moe.rukamori.archivetune.playback.api.PlaybackMetadata
import moe.rukamori.archivetune.playback.api.PlaybackSnapshot
import moe.rukamori.archivetune.playback.api.PlaybackSource

class DesktopDeviceRemotePolicyTest {
    @Test
    fun throttlesSmooth250msTicksAndPublishesRealChanges() {
        val base = SocialDevicePlaybackState(
            isPlaying = true,
            songId = "song1234567",
            title = "Song",
            positionMs = 5_000L,
            durationMs = 120_000L,
            volume = 0.8f,
            updatedAt = 1_000L,
        )
        assertTrue(shouldPublishDevicePlaybackState(null, 0L, base, 1_000L))
        assertFalse(shouldPublishDevicePlaybackState(base, 1_000L, base.copy(positionMs = 5_250L), 1_250L))
        assertTrue(shouldPublishDevicePlaybackState(base, 1_000L, base.copy(positionMs = 30_000L), 1_500L))
        assertTrue(shouldPublishDevicePlaybackState(base, 1_000L, base.copy(isPlaying = false), 1_250L))
        assertTrue(shouldPublishDevicePlaybackState(base, 1_000L, base.copy(positionMs = 20_000L), 16_000L))
    }

    @Test
    fun transferQueueSkipsLocalOnlyTracksAndPreservesCurrentIndex() {
        val local = PlaybackItem(
            PlaybackMetadata(id = "local:abc", title = "Local MP3", artists = listOf(PlaybackArtist(name = "Me"))),
            PlaybackSource.LocalFile("/tmp/test.mp3"),
        )
        val remoteA = PlaybackItem(
            PlaybackMetadata(id = "dQw4w9WgXcQ", title = "Song A", artists = listOf(PlaybackArtist(name = "Artist A"))),
        )
        val downloadedYt = PlaybackItem(
            PlaybackMetadata(id = "9bZkp7q19f0", title = "Song B", artists = listOf(PlaybackArtist(name = "Artist B"))),
            PlaybackSource.LocalFile("/downloads/songb.opus"),
        )
        val snapshot = PlaybackSnapshot(
            queue = listOf(local, remoteA, downloadedYt),
            currentIndex = 2,
            queueTitle = "My Mix",
        )
        val queue = buildTransferQueue(snapshot)
        assertNotNull(queue)
        assertEquals(listOf("dQw4w9WgXcQ", "9bZkp7q19f0"), queue.songs.map { it.id })
        assertEquals(1, queue.currentIndex)
        assertEquals("My Mix", queue.title)
    }
}
