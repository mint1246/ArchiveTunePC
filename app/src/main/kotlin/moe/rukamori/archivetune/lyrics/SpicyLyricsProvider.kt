/*
 * ArchiveTune (2026)
 * Ac Rukamori ? github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics

import android.content.Context
import android.util.Log
import moe.rukamori.archivetune.constants.EnableSpicyLyricsKey
import moe.rukamori.archivetune.spicylyrics.SpicyLyrics
import moe.rukamori.archivetune.utils.GlobalLog
import moe.rukamori.archivetune.utils.dataStore
import moe.rukamori.archivetune.utils.get

object SpicyLyricsProvider : LyricsProvider {
    init {
        SpicyLyrics.logger = { message ->
            GlobalLog.append(Log.INFO, "SpicyLyrics", message)
        }
    }

    override val name = "SpicyLyrics"

    override fun isEnabled(context: Context): Boolean = context.dataStore[EnableSpicyLyricsKey] ?: true

    override suspend fun getLyrics(
        id: String,
        title: String,
        artist: String,
        album: String?,
        duration: Int,
    ): Result<String> =
        SpicyLyrics.getLyrics(
            title = title,
            artist = artist,
            album = album,
            durationSeconds = duration,
        )

    override suspend fun getAllLyrics(
        id: String,
        title: String,
        artist: String,
        album: String?,
        duration: Int,
        callback: (String) -> Unit,
    ) {
        SpicyLyrics.getLyrics(
            title = title,
            artist = artist,
            album = album,
            durationSeconds = duration,
        ).onSuccess { lyrics ->
            if (lyrics.isNotBlank()) {
                callback(lyrics)
            }
        }
    }
}
