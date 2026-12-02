package moe.rukamori.archivetune.desktop.social

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.json.JSONObject

class DesktopSocialDevicesTest {
    @Test
    fun parsesAndEncodesDeviceStateAndCommands() {
        val state = SocialDevicePlaybackState(
            isPlaying = true,
            songId = "abc12345678",
            title = "Midnight City",
            artist = "M83",
            artworkUrl = "https://example.com/art.png",
            positionMs = 20_000L,
            durationMs = 240_000L,
            volume = 0.65f,
            shuffleEnabled = true,
            repeatMode = SocialDeviceRepeatMode.ALL,
            canSkipNext = true,
            canSkipPrevious = true,
            updatedAt = 5_000L,
        )
        val parsedState = parseDevicePlaybackState(state.toWireJson())
        assertEquals(true, parsedState.isPlaying)
        assertEquals("abc12345678", parsedState.songId)
        assertEquals("Midnight City", parsedState.title)
        assertEquals(0.65f, parsedState.volume)
        assertEquals(SocialDeviceRepeatMode.ALL, parsedState.repeatMode)
        assertEquals(25_000L, parsedState.estimatedPositionMs(10_000L, 15_000L))

        val command = SocialDeviceCommand(
            commandId = "cmd-1",
            targetDeviceId = "phone-9",
            fromDeviceId = "pc-1",
            action = SocialDeviceCommandAction.PLAY_QUEUE,
            positionMs = 33_000L,
            autoPlay = true,
            queue = SocialSharedQueue(
                title = "Favorites",
                songs = listOf(SocialSharedSong("abc12345678", "Midnight City", "M83")),
                currentIndex = 0,
            ),
        )
        val decoded = parseDeviceCommand(command.toJson(includeType = true))
        assertNotNull(decoded)
        assertEquals(SocialDeviceCommandAction.PLAY_QUEUE, decoded.action)
        assertEquals("phone-9", decoded.targetDeviceId)
        assertEquals(33_000L, decoded.positionMs)
        assertEquals(1, decoded.queue?.songs?.size)

        val deviceJson = JSONObject()
            .put("deviceId", "phone-9")
            .put("name", "Pixel 9")
            .put("platform", "android")
            .put("connectedAt", 123L)
            .put("playback", state.toWireJson())
        val device = parseDevice(deviceJson, receivedAtLocalMs = 50_000L)
        assertEquals("Pixel 9", device.name)
        assertEquals(SocialDevicePlatform.ANDROID, device.platform)
        assertEquals(50_000L, device.receivedAtLocalMs)
    }
}
