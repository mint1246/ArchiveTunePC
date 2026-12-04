/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics

import android.content.Context
import moe.rukamori.archivetune.constants.EnableWebAiLyricsKey
import moe.rukamori.archivetune.lyrics.ai.AndroidLyricsAiModelStore
import moe.rukamori.archivetune.lyrics.ai.AndroidMiniJevLinkScorer
import moe.rukamori.archivetune.lyrics.ai.AndroidMmBertLyricsClassifier
import moe.rukamori.archivetune.lyrics.ai.AndroidWebAiLyricsExtractor
import moe.rukamori.archivetune.lyrics.ai.AndroidWebLyricsSearchClient
import moe.rukamori.archivetune.modelruntime.AndroidOnnxRuntime
import moe.rukamori.archivetune.utils.dataStore
import moe.rukamori.archivetune.utils.get
import java.io.File

/**
 * On-device Web Search + AI lyrics provider backed by DuckDuckGo/Genius/Bandcamp/Letras/Musixmatch
 * search, Mini-Jev link navigation, and Dawn WebGPU mmBERT line extraction.
 */
class WebAiLyricsProvider(
    context: Context,
) : LyricsProvider {
    override val name: String = PROVIDER_NAME

    private val appContext = context.applicationContext
    private val modelStore by lazy {
        AndroidLyricsAiModelStore(File(appContext.noBackupFilesDir, "models"))
    }
    private val runtime by lazy { AndroidOnnxRuntime(appContext) }
    private val classifier by lazy {
        AndroidMmBertLyricsClassifier(modelStore = modelStore, runtime = runtime)
    }
    private val linkScorer by lazy {
        AndroidMiniJevLinkScorer(modelStore = modelStore, runtime = runtime)
    }
    private val extractor by lazy {
        AndroidWebAiLyricsExtractor(
            searchClient = AndroidWebLyricsSearchClient(),
            cacheDirectory = appContext.cacheDir,
            classifier = classifier,
            linkScorer = linkScorer,
        )
    }

    override fun isEnabled(context: Context): Boolean = context.dataStore[EnableWebAiLyricsKey] ?: true

    override suspend fun getLyrics(
        id: String,
        title: String,
        artist: String,
        album: String?,
        duration: Int,
    ): Result<String> =
        runCatching {
            val text = extractor.fetchLyrics(artist = artist, title = title).trim()
            if (text.isEmpty()) {
                throw IllegalStateException("Web Search + AI found no matching lyrics")
            }
            text
        }

    companion object {
        const val PROVIDER_NAME = "Web Search + AI"
    }
}
