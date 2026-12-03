package moe.rukamori.archivetune.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidDeviceRemotePolicyTest {
    @Test
    fun suppressesRoutinePlaybackTicksButPublishesSeekPlayChangeAndHeartbeat() {
        val initial = SocialDevicePlaybackState(
            isPlaying = true,
            songId = "vid1",
            title = "Track",
            positionMs = 10_000L,
            durationMs = 180_000L,
            volume = 0.5f,
            updatedAt = 1_000L,
        )
        assertTrue(shouldPublishAndroidDeviceState(null, 0L, initial, 1_000L))

        val smoothTick = initial.copy(positionMs = 11_000L, updatedAt = 2_000L)
        assertFalse(shouldPublishAndroidDeviceState(initial, 1_000L, smoothTick, 2_000L))

        val seeked = initial.copy(positionMs = 45_000L, updatedAt = 2_000L)
        assertTrue(shouldPublishAndroidDeviceState(initial, 1_000L, seeked, 2_000L))

        val paused = initial.copy(isPlaying = false, positionMs = 11_000L, updatedAt = 2_000L)
        assertTrue(shouldPublishAndroidDeviceState(initial, 1_000L, paused, 2_000L))

        val louder = initial.copy(positionMs = 11_000L, volume = 0.6f, updatedAt = 2_000L)
        assertTrue(shouldPublishAndroidDeviceState(initial, 1_000L, louder, 2_000L))

        val heartbeat = initial.copy(positionMs = 25_000L, updatedAt = 16_000L)
        assertTrue(shouldPublishAndroidDeviceState(initial, 1_000L, heartbeat, 16_000L))
    }

    @Test
    fun defaultsToAndroidUnlessRemoteIsActiveOrAlreadyConnected() {
        val phone = SocialDevice(deviceId = "phone-1", name = "Phone", platform = SocialDevicePlatform.ANDROID)
        val idlePc = SocialDevice(
            deviceId = "pc-1",
            name = "Home PC",
            platform = SocialDevicePlatform.WINDOWS,
            playback = SocialDevicePlaybackState(isPlaying = false, songId = "v1", title = "Song", updatedAt = 100L),
        )
        val playingPc = idlePc.copy(playback = idlePc.playback.copy(isPlaying = true, updatedAt = 200L))

        // Idle/paused PC does NOT hijack Android by default.
        val (s1, active1) = reduceActiveAndroidRemoteDeviceSelection(
            previous = AndroidDeviceAutoSelectionState(),
            devices = listOf(phone, idlePc),
            ownDeviceId = "phone-1",
            localIsPlaying = false,
        )
        assertNull(active1)

        // Actively playing PC auto-attaches to the main player bar on Android!
        val (s2, active2) = reduceActiveAndroidRemoteDeviceSelection(
            previous = s1,
            devices = listOf(phone, playingPc),
            ownDeviceId = "phone-1",
            localIsPlaying = false,
        )
        assertEquals("pc-1", active2?.deviceId)

        // Pausing the PC while already connected keeps Android attached to the PC.
        val (s3, active3) = reduceActiveAndroidRemoteDeviceSelection(
            previous = s2,
            devices = listOf(phone, idlePc),
            ownDeviceId = "phone-1",
            localIsPlaying = false,
        )
        assertEquals("pc-1", active3?.deviceId)

        // Starting playback on Android takes back control locally.
        val (_, active4) = reduceActiveAndroidRemoteDeviceSelection(
            previous = s3,
            devices = listOf(phone, playingPc),
            ownDeviceId = "phone-1",
            localIsPlaying = true,
        )
        assertNull(active4)
    }

    @Test
    fun remoteMediaMetadataKeepsArtistCleanWithoutDeviceName() {
        val pc = SocialDevice(
            deviceId = "pc-1",
            name = "mint-pc",
            platform = SocialDevicePlatform.LINUX,
            playback = SocialDevicePlaybackState(
                isPlaying = true,
                songId = "abc12345678",
                title = "Nightcall",
                artist = "Kavinsky",
                artworkUrl = "https://example.com/art.jpg",
                durationMs = 258_000L,
            ),
        )
        val metadata = pc.toRemoteMediaMetadata()
        assertEquals("abc12345678", metadata.id)
        assertEquals("Nightcall", metadata.title)
        assertEquals(listOf("Kavinsky"), metadata.artists.map { it.name })
        assertEquals(258, metadata.duration)
        assertEquals("https://example.com/art.jpg", metadata.thumbnailUrl)
    }

    @Test
    fun resolvesAndroidJumpQueueIndexAndPublishesQueueUpdates() {
        val ids = (0..649).map { "vid-$it" }
        assertEquals(153, resolveAndroidJumpQueueIndex(ids, currentIndex = 649, requestedIndex = 3, requestedSongId = "vid-153"))
        val metadata69 = (0 until 69).map { i ->
            moe.rukamori.archivetune.models.MediaMetadata(
                id = "vid${i.toString().padStart(8, '0')}",
                title = "Track $i",
                artists = emptyList(),
                duration = 180,
            )
        }
        val synced69 = buildSocialSharedQueue("69 Mix", metadata69, currentIndex = 68, maxSongs = MAX_DEVICE_SYNC_QUEUE_SONGS)
        assertEquals(69, synced69?.songs?.size)
        assertEquals(68, synced69?.currentIndex)

        val metadata650 = (0 until 650).map { i ->
            moe.rukamori.archivetune.models.MediaMetadata(
                id = "big${i.toString().padStart(8, '0')}",
                title = "Big $i",
                artists = emptyList(),
                duration = 180,
            )
        }
        val synced650 = buildSocialSharedQueue("Huge", metadata650, currentIndex = 649, maxSongs = MAX_DEVICE_SYNC_QUEUE_SONGS)
        assertEquals(500, synced650?.songs?.size)
        assertEquals(499, synced650?.currentIndex)
        assertEquals("big00000150", synced650?.songs?.first()?.id)
        assertEquals("big00000649", synced650?.songs?.last()?.id)

        val base = SocialDevicePlaybackState(isPlaying = true, songId = "vid-1", title = "One", positionMs = 1_000L)
        val withQueue = base.copy(
            queue = SocialSharedQueue(
                title = "PC Queue",
                songs = listOf(SocialSharedSong(id = "vid-1", title = "One", artist = "A")),
                currentIndex = 0,
            ),
        )
        assertTrue(shouldPublishAndroidDeviceState(base, 1_000L, withQueue, 1_100L))
    }
}
