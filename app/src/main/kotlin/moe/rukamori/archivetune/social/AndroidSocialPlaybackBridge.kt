/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.social

import moe.rukamori.archivetune.models.MediaMetadata
import java.net.URI
import java.util.Locale

internal fun MediaMetadata.toSocialSharedSongOrNull(): SocialSharedSong? {
    if (!id.isShareableSocialMediaId()) return null
    return SocialSharedSong(
        id = id,
        title = title,
        artist = artists.joinToString { it.name }.takeIf(String::isNotBlank),
        artworkUrl = thumbnailUrl,
        durationMs = duration.takeIf { it > 0 }?.toLong()?.times(1_000L),
    )
}

internal fun SocialSharedSong.toPlaybackMediaMetadata(): MediaMetadata =
    MediaMetadata(
        id = id,
        title = title,
        artists = artist
            ?.takeIf(String::isNotBlank)
            ?.let { listOf(MediaMetadata.Artist(id = null, name = it)) }
            .orEmpty(),
        duration = durationMs?.takeIf { it > 0L }?.div(1_000L)?.toInt() ?: -1,
        thumbnailUrl = artworkUrl,
    )

internal const val MAX_CHAT_SHARED_QUEUE_SONGS = 50
internal const val MAX_DEVICE_SYNC_QUEUE_SONGS = 500

internal fun computeAndroidQueueWindowStart(
    totalSize: Int,
    currentIndex: Int,
    maxSongs: Int,
): Int {
    if (totalSize <= maxSongs || maxSongs <= 0) return 0
    val clampedCurrent = currentIndex.coerceIn(0, totalSize - 1)
    val leadBehind = maxSongs / 4
    return (clampedCurrent - leadBehind).coerceIn(0, totalSize - maxSongs)
}

internal fun buildSocialSharedQueue(
    title: String?,
    metadata: List<MediaMetadata?>,
    currentIndex: Int,
    maxSongs: Int = MAX_CHAT_SHARED_QUEUE_SONGS,
): SocialSharedQueue? {
    val shareable = metadata.mapIndexedNotNull { sourceIndex, item ->
        item?.toSocialSharedSongOrNull()?.let { sourceIndex to it }
    }
    if (shareable.isEmpty()) return null

    val currentPosInShareable = shareable.indexOfFirst { it.first == currentIndex }
        .takeIf { it >= 0 }
        ?: 0
    val windowStart = computeAndroidQueueWindowStart(shareable.size, currentPosInShareable, maxSongs)
    val window = shareable.drop(windowStart).take(maxSongs)
    val sharedCurrentIndex = (currentPosInShareable - windowStart).coerceIn(0, window.lastIndex)
    return SocialSharedQueue(
        title = title,
        songs = window.map { it.second },
        currentIndex = sharedCurrentIndex,
    )
}

internal fun socialPresenceForPlayback(
    metadata: MediaMetadata?,
    isPlaying: Boolean,
): SocialPresence {
    val song = if (isPlaying) metadata?.toSocialSharedSongOrNull() else null
    return if (song == null) {
        SocialPresence()
    } else {
        SocialPresence(
            songId = song.id,
            title = song.title,
            artist = song.artist,
            artworkUrl = song.artworkUrl,
        )
    }
}

private fun String.isShareableSocialMediaId(): Boolean {
    val scheme = runCatching { URI(this).scheme?.lowercase(Locale.US) }.getOrNull()
    return scheme !in setOf("content", "file", "android.resource")
}
