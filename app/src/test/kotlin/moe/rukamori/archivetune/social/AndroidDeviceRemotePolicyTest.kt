package moe.rukamori.archivetune.social

import org.junit.Assert.assertFalse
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

        // Normal 1s progression while playing does not spam updates.
        val smoothTick = initial.copy(positionMs = 11_000L, updatedAt = 2_000L)
        assertFalse(shouldPublishAndroidDeviceState(initial, 1_000L, smoothTick, 2_000L))

        // Seeking jumps position beyond expected progress -> publish immediately.
        val seeked = initial.copy(positionMs = 45_000L, updatedAt = 2_000L)
        assertTrue(shouldPublishAndroidDeviceState(initial, 1_000L, seeked, 2_000L))

        // Pause publishes immediately.
        val paused = initial.copy(isPlaying = false, positionMs = 11_000L, updatedAt = 2_000L)
        assertTrue(shouldPublishAndroidDeviceState(initial, 1_000L, paused, 2_000L))

        // Volume change >= 2% publishes immediately.
        val louder = initial.copy(positionMs = 11_000L, volume = 0.6f, updatedAt = 2_000L)
        assertTrue(shouldPublishAndroidDeviceState(initial, 1_000L, louder, 2_000L))

        // Periodic 15s drift heartbeat while playing publishes.
        val heartbeat = initial.copy(positionMs = 25_000L, updatedAt = 16_000L)
        assertTrue(shouldPublishAndroidDeviceState(initial, 1_000L, heartbeat, 16_000L))
    }
}
