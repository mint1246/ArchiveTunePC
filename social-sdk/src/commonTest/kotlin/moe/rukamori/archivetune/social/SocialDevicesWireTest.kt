package moe.rukamori.archivetune.social

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SocialDevicesWireTest {
    @Test
    fun parsesDevicesUpdateAndExtrapolatesPosition() {
        val raw = """
            {
              "type": "devices.update",
              "serverAt": 5000,
              "devices": [
                {
                  "deviceId": "pc-1",
                  "name": "Mint PC",
                  "platform": "windows",
                  "connectedAt": 1000,
                  "playback": {
                    "isPlaying": true,
                    "songId": "vid123",
                    "title": "Test Song",
                    "artist": "Test Artist",
                    "artworkUrl": "https://example.com/art.jpg",
                    "positionMs": 10000,
                    "durationMs": 60000,
                    "volume": 0.75,
                    "shuffleEnabled": true,
                    "repeatMode": "all",
                    "canSkipNext": true,
                    "canSkipPrevious": false,
                    "updatedAt": 4900
                  }
                }
              ]
            }
        """.trimIndent()

        val frame = assertIs<SocialRealtimeFrame.Devices>(SocialWireJson.parseRealtimeFrame(raw) { 20_000L })
        assertEquals(1, frame.devices.size)
        val device = frame.devices.single()
        assertEquals("pc-1", device.deviceId)
        assertEquals("Mint PC", device.name)
        assertEquals(SocialDevicePlatform.WINDOWS, device.platform)
        assertEquals(20_000L, device.receivedAtLocalMs)
        assertEquals(0.75f, device.playback.volume)
        assertEquals(SocialDeviceRepeatMode.ALL, device.playback.repeatMode)
        assertEquals(15_000L, device.playback.estimatedPositionMs(device.receivedAtLocalMs, 25_000L))
        assertEquals(60_000L, device.playback.estimatedPositionMs(device.receivedAtLocalMs, 999_000L))
    }

    @Test
    fun roundTripsDeviceCommandWithQueuePayload() {
        val command = SocialDeviceCommand(
            commandId = "cmd-42",
            targetDeviceId = "phone-1",
            fromDeviceId = "pc-1",
            action = SocialDeviceCommandAction.PLAY_QUEUE,
            positionMs = 12_345L,
            autoPlay = true,
            queue = SocialSharedQueue(
                title = "Roadtrip",
                songs = listOf(SocialSharedSong("v1", "Track 1", "Artist 1", "https://example.com/1.jpg")),
                currentIndex = 0,
            ),
        )
        val encoded = SocialWireJson.encodeDeviceCommandPayload(command, includeType = true)
        assertEquals("device.command", encoded["type"]?.toString()?.trim('"'))
        val wrapped = """{"type":"device.command","command":$encoded}"""
        val frame = assertIs<SocialRealtimeFrame.DeviceCommand>(SocialWireJson.parseRealtimeFrame(wrapped) { 1L })
        assertEquals(SocialDeviceCommandAction.PLAY_QUEUE, frame.command.action)
        assertEquals(12_345L, frame.command.positionMs)
        assertEquals(true, frame.command.autoPlay)
        assertEquals("Roadtrip", frame.command.queue?.title)
        assertEquals("v1", frame.command.queue?.songs?.single()?.id)
    }

    @Test
    fun encodesHelloAndDeviceStateFrames() {
        val hello = SocialWireJson.encodeDeviceHello("Pixel 9", SocialDevicePlatform.ANDROID).toString()
        assertTrue(hello.contains("\"type\":\"device.hello\""))
        assertTrue(hello.contains("\"platform\":\"android\""))

        val state = SocialWireJson.encodeDeviceState(
            SocialDevicePlaybackState(
                isPlaying = true,
                songId = "abc",
                title = "Song",
                positionMs = 3_000L,
                durationMs = 90_000L,
                volume = 0.5f,
                repeatMode = SocialDeviceRepeatMode.ONE,
            ),
        ).toString()
        assertTrue(state.contains("\"type\":\"device.state\""))
        assertTrue(state.contains("\"repeatMode\":\"one\""))
    }
}
