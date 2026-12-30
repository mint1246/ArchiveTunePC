/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

data class MusicStorageUsage(
    val downloadsBytes: Long = 0L,
    val songCacheBytes: Long = 0L,
    val imageCacheBytes: Long = 0L,
)

/**
 * Optional native platform hooks (iOS UIKit/Foundation/Keychain/WebKit).
 * Defaults are safe no-ops so JVM unit tests run deterministically without OS dependencies.
 */
interface MusicPlatformBridge {
    val canShare: Boolean get() = false
    val canPostStory: Boolean get() = canShare
    val canDownload: Boolean get() = false
    val canImportLocalFiles: Boolean get() = false
    val canSignInYouTube: Boolean get() = false
    val canBackupRestore: Boolean get() = false

    fun shareText(text: String) {}
    fun copyToClipboard(text: String) {}
    fun openUrl(url: String) {}
    fun setKeepScreenAwake(enabled: Boolean) {}

    suspend fun postWrappedStory(
        card: WrappedStoryCardPayload,
        preferInstagram: Boolean = true,
    ): Result<String> {
        shareText(card.fallbackShareText)
        return Result.success("Shared text recap")
    }

    suspend fun saveWrappedStory(
        card: WrappedStoryCardPayload,
    ): Result<String> = Result.failure(UnsupportedOperationException("Story image save unavailable on this platform"))

    suspend fun downloadAudio(
        trackId: String,
        source: ResolvedAudio,
        onProgress: (Float) -> Unit = {},
    ): Result<Pair<String, Long>> = Result.failure(UnsupportedOperationException("Downloads unavailable"))

    fun deleteLocalFile(fileUrl: String) {}
    fun fileExists(fileUrl: String): Boolean = false

    suspend fun importLocalAudioFiles(): List<MusicTrack> = emptyList()
    suspend fun importBackupJson(): String? = null

    suspend fun signInYouTube(): Result<MusicYouTubeAuth> =
        Result.failure(UnsupportedOperationException("YouTube sign-in unavailable"))

    fun loadYouTubeAuth(): MusicYouTubeAuth? = null
    fun saveYouTubeAuth(auth: MusicYouTubeAuth?) {}

    fun computeStorageUsage(): MusicStorageUsage = MusicStorageUsage()
    fun clearImageCache() {}
    fun clearAudioCache() {}

    /** Optional persistent byte cache for verified R2 neural spatializer weights. */
    fun readCachedSpatialModelBytes(): ByteArray? = null
    fun writeCachedSpatialModelBytes(bytes: ByteArray) {}
}

object NoOpPlatformBridge : MusicPlatformBridge
