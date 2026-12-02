package moe.rukamori.archivetune.social

interface SocialRealtimeTransport : AutoCloseable {
    suspend fun connect(
        token: String,
        deviceId: String,
        onConnected: suspend () -> Unit,
        onMessage: (String) -> Unit,
    )

    suspend fun connect(
        token: String,
        deviceId: String,
        deviceName: String?,
        platform: SocialDevicePlatform,
        onConnected: suspend () -> Unit,
        onMessage: (String) -> Unit,
    ) = connect(token, deviceId, onConnected, onMessage)

    suspend fun publishPresence(presence: SocialPresence)
    suspend fun publishDeviceHello(name: String, platform: SocialDevicePlatform) = Unit
    suspend fun publishDeviceState(playback: SocialDevicePlaybackState) = Unit
    suspend fun sendDeviceCommand(command: SocialDeviceCommand): Boolean = false
    fun disconnect()
}
