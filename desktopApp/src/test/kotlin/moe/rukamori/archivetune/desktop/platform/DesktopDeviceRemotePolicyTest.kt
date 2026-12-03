package moe.rukamori.archivetune.desktop.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.rukamori.archivetune.desktop.social.SocialDevice
import moe.rukamori.archivetune.desktop.social.SocialDevicePlaybackState
import moe.rukamori.archivetune.desktop.social.SocialDevicePlatform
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
    fun autoAttachesOnlyWhenRemoteIsActivelyPlayingAndStaysConnectedWhenPaused() {
        val pc = SocialDevice(deviceId = "pc-1", name = "PC", platform = SocialDevicePlatform.WINDOWS)
        val pausedPhone = SocialDevice(
            deviceId = "phone-1",
            name = "Pixel",
            platform = SocialDevicePlatform.ANDROID,
            playback = SocialDevicePlaybackState(isPlaying = false, songId = "v1", title = "Paused Song", updatedAt = 100L),
        )
        val playingPhone = pausedPhone.copy(
            playback = pausedPhone.playback.copy(isPlaying = true, updatedAt = 200L),
        )

        // 1. Remote is merely paused and was NOT previously connected -> stay local.
        val (s1, active1) = reduceActiveRemoteDeviceSelection(
            previous = DeviceAutoSelectionState(),
            devices = listOf(pc, pausedPhone),
            ownDeviceId = "pc-1",
            localIsPlaying = false,
        )
        assertNull(active1)

        // 2. Remote becomes actively playing while local is idle -> auto-attach by default!
        val (s2, active2) = reduceActiveRemoteDeviceSelection(
            previous = s1,
            devices = listOf(pc, playingPhone),
            ownDeviceId = "pc-1",
            localIsPlaying = false,
        )
        assertEquals("phone-1", active2?.deviceId)

        // 3. Remote is paused while already connected -> stay connected to phone-1!
        val (s3, active3) = reduceActiveRemoteDeviceSelection(
            previous = s2,
            devices = listOf(pc, pausedPhone),
            ownDeviceId = "pc-1",
            localIsPlaying = false,
        )
        assertEquals("phone-1", active3?.deviceId)

        // 4. Local playback starts -> automatically switch back to local device.
        val (s4, active4) = reduceActiveRemoteDeviceSelection(
            previous = s3,
            devices = listOf(pc, playingPhone),
            ownDeviceId = "pc-1",
            localIsPlaying = true,
        )
        assertNull(active4)

        // 5. Explicit user choice of local suppresses auto-reattach while phone keeps playing,
        //    but clears once phone stops playing.
        val suppressed = s4.copy(connectedDeviceId = null, userChoseLocalOverDeviceId = "phone-1", wasLocalPlaying = false)
        val (s5, active5) = reduceActiveRemoteDeviceSelection(
            previous = suppressed,
            devices = listOf(pc, playingPhone),
            ownDeviceId = "pc-1",
            localIsPlaying = false,
        )
        assertNull(active5)

        val (s6, active6) = reduceActiveRemoteDeviceSelection(
            previous = s5,
            devices = listOf(pc, pausedPhone),
            ownDeviceId = "pc-1",
            localIsPlaying = false,
        )
        assertNull(active6)
        assertNull(s6.userChoseLocalOverDeviceId)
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
