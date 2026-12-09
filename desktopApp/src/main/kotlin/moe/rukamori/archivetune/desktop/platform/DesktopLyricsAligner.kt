/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.desktop.platform

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.desktop.lyrics.LyricsTimeline
import moe.rukamori.archivetune.desktop.lyrics.TimedLyricLine
import moe.rukamori.archivetune.desktop.lyrics.TimedWord
import moe.rukamori.archivetune.playback.api.PlaybackItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local forced-alignment service powered by ArchiveTune's shared ONNX runner:
 * - `zipa-small` multilingual IPA CTC acoustic model (int8 ONNX)
 * - `renikud-onnx` Hebrew G2P model (lazy-loaded only when Hebrew lines are present)
 * - `espeak-ng` for non-Hebrew G2P when available on the system or bundled alongside the app
 */
class DesktopLyricsAligner(
    private val cacheDirectory: Path,
    private val modelDirectory: Path,
    private val manifestUrl: String,
    private val decodeInput: suspend (PlaybackItem, Path, Int, Int) -> Unit,
    private val onFailure: (PlaybackItem, Throwable) -> Unit = { _, _ -> },
) {
    suspend fun align(
        item: PlaybackItem,
        lines: List<String>,
    ): Result<LyricsTimeline> =
        withContext(Dispatchers.IO) {
            try {
                val cleanLines = lines.map(String::trim).filter(String::isNotEmpty)
                if (cleanLines.isEmpty()) {
                    throw IllegalStateException("No lyric lines available to align")
                }

                readCached(item, cleanLines)?.let { return@withContext Result.success(it) }

                val runner =
                    DesktopModelRuntime.findRunner()
                        ?: throw IllegalStateException("Local model runner is unavailable")

                val zipaBundle =
                    DesktopModelRuntime.ensureModel(
                        modelDirectory,
                        DesktopModels.ALIGNER_ZIPA,
                        manifestUrl,
                    )

                val needsHebrewG2p = cleanLines.any { line -> line.any(::isHebrewChar) }
                val renikudModel: Path? =
                    if (needsHebrewG2p) {
                        DesktopModelRuntime.ensureModel(
                            modelDirectory,
                            DesktopModels.G2P_RENIKUD,
                            manifestUrl,
                        ).model
                    } else {
                        DesktopModelRuntime.findModel(modelDirectory, DesktopModels.G2P_RENIKUD)?.model
                    }

                val espeakPath = findEspeakExecutable()

                val directory = alignCacheDirectory()
                Files.createDirectories(directory)
                val key = cacheKey(item, cleanLines)
                val audioWav = directory.resolve("." + key + ".audio.wav")
                val lyricsJson = directory.resolve("." + key + ".lyrics.json")
                val outputJson = directory.resolve("." + key + ".aligned.json")

                try {
                    Files.deleteIfExists(audioWav)
                    Files.deleteIfExists(lyricsJson)
                    Files.deleteIfExists(outputJson)

                    decodeInput(item, audioWav, 16_000, 1)
                    currentCoroutineContext().ensureActive()

                    val payload = JSONObject().put("lines", JSONArray(cleanLines))
                    Files.writeString(lyricsJson, payload.toString(), StandardCharsets.UTF_8)

                    runAligner(
                        runner = runner,
                        audioWav = audioWav,
                        lyricsJson = lyricsJson,
                        outputJson = outputJson,
                        zipaModel = zipaBundle.model,
                        zipaTokens = zipaBundle.asset("tokens"),
                        renikudModel = renikudModel,
                        espeakPath = espeakPath,
                    )
                    currentCoroutineContext().ensureActive()

                    val timeline = parseAlignedTimeline(outputJson)
                    writeCache(item, cleanLines, timeline)
                    Result.success(timeline)
                } finally {
                    runCatching { Files.deleteIfExists(audioWav) }
                    runCatching { Files.deleteIfExists(lyricsJson) }
                    runCatching { Files.deleteIfExists(outputJson) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                onFailure(item, error)
                Result.failure(error)
            }
        }

    private suspend fun runAligner(
        runner: Path,
        audioWav: Path,
        lyricsJson: Path,
        outputJson: Path,
        zipaModel: Path,
        zipaTokens: Path,
        renikudModel: Path?,
        espeakPath: Path?,
    ) {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6).toString()
        val command =
            mutableListOf(
                runner.toString(),
                "align",
                "--audio", audioWav.toString(),
                "--lyrics", lyricsJson.toString(),
                "--output", outputJson.toString(),
                "--zipa-model", zipaModel.toString(),
                "--zipa-tokens", zipaTokens.toString(),
                "--threads", threads,
            )
        if (renikudModel != null) {
            command += listOf("--renikud-model", renikudModel.toString())
        }
        if (espeakPath != null) {
            command += listOf("--espeak", espeakPath.toString())
        }
        System.getenv("ARCHIVETUNE_ESPEAK_LIB")
            ?.takeIf(String::isNotBlank)
            ?.let(Path::of)
            ?.takeIf(Files::isRegularFile)
            ?.let { command += listOf("--espeak-lib", it.toString()) }
        System.getenv("ARCHIVETUNE_ESPEAK_DATA")
            ?.takeIf(String::isNotBlank)
            ?.let(Path::of)
            ?.takeIf(Files::isDirectory)
            ?.let { command += listOf("--espeak-data", it.toString()) }

        val builder =
            ProcessBuilder(command)
                .directory(runner.parent?.toFile())
                .redirectErrorStream(true)
        DesktopModelRuntime.configureRunnerEnvironment(builder, runner)
        val process = builder.start()
        val cancellationMonitor = CoroutineScope(currentCoroutineContext()).stopAlignProcessOnCancellation(process)
        var workerError: String? = null
        try {
            BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).useLines { lines ->
                lines.forEach { line ->
                    val event = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
                    if (event.optString("type") == "error") {
                        workerError = event.optString("message").takeIf(String::isNotBlank)
                    }
                }
            }
            val exit = process.waitFor()
            if (exit != 0 || !Files.isRegularFile(outputJson)) {
                throw IllegalStateException(workerError ?: "Forced alignment runner exited with code $exit")
            }
        } finally {
            cancellationMonitor.cancel()
            stopAlignProcess(process)
        }
    }

    private fun parseAlignedTimeline(path: Path): LyricsTimeline =
        parseAlignedTimeline(JSONObject(Files.readString(path, StandardCharsets.UTF_8)))

    internal fun parseAlignedTimeline(root: JSONObject): LyricsTimeline {
        val linesJson = root.getJSONArray("lines")
        val lines =
            buildList {
                for (index in 0 until linesJson.length()) {
                    val lineObj = linesJson.getJSONObject(index)
                    val text = lineObj.optString("text").trim()
                    if (text.isEmpty()) continue
                    val startMs = lineObj.optLong("start_ms", 0L).coerceAtLeast(0L)
                    val endMs = lineObj.optLong("end_ms", startMs + 1L).coerceAtLeast(startMs + 1L)
                    val wordsJson = lineObj.optJSONArray("words")
                    val words =
                        buildList {
                            if (wordsJson != null) {
                                for (wIdx in 0 until wordsJson.length()) {
                                    val wObj = wordsJson.getJSONObject(wIdx)
                                    val wText = wObj.optString("text").trim()
                                    if (wText.isEmpty()) continue
                                    val wStart = wObj.optLong("start_ms", startMs).coerceAtLeast(0L)
                                    val wEnd = wObj.optLong("end_ms", wStart + 1L).coerceAtLeast(wStart + 1L)
                                    add(TimedWord(text = wText, startTimeMs = wStart, endTimeMs = wEnd))
                                }
                            }
                        }
                    val isBackground = lineObj.optBoolean("is_background", false)
                    add(
                        TimedLyricLine(
                            text = text,
                            startTimeMs = startMs,
                            endTimeMs = endMs,
                            words = words,
                            isBackground = isBackground,
                        ),
                    )
                }
            }
        if (lines.isEmpty()) {
            throw IllegalStateException("Forced alignment produced no timed lyric lines")
        }
        return LyricsTimeline(lines = lines, synchronized = true)
    }

    fun readCachedTimeline(
        item: PlaybackItem,
        lines: List<String>,
    ): LyricsTimeline? {
        val cleanLines = lines.map(String::trim).filter(String::isNotEmpty)
        if (cleanLines.isEmpty()) return null
        return readCached(item, cleanLines)
    }

    private fun readCached(item: PlaybackItem, lines: List<String>): LyricsTimeline? {
        val path = cacheFile(item, lines)
        if (!Files.isRegularFile(path)) return null
        return runCatching {
            val root = JSONObject(Files.readString(path, StandardCharsets.UTF_8))
            if (root.optString("modelVersion") != cacheModelVersion()) return@runCatching null
            parseAlignedTimeline(root.getJSONObject("result"))
        }.getOrNull()
    }

    private fun writeCache(item: PlaybackItem, lines: List<String>, timeline: LyricsTimeline) {
        val path = cacheFile(item, lines)
        Files.createDirectories(path.parent)
        val linesArray = JSONArray()
        for (line in timeline.lines) {
            val wordsArray = JSONArray()
            for (word in line.words) {
                wordsArray.put(
                    JSONObject()
                        .put("text", word.text)
                        .put("start_ms", word.startTimeMs)
                        .put("end_ms", word.endTimeMs),
                )
            }
            linesArray.put(
                JSONObject()
                    .put("text", line.text)
                    .put("start_ms", line.startTimeMs ?: 0L)
                    .put("end_ms", line.endTimeMs ?: ((line.startTimeMs ?: 0L) + 1L))
                    .put("is_background", line.isBackground)
                    .put("words", wordsArray),
            )
        }
        val root =
            JSONObject()
                .put("modelVersion", cacheModelVersion())
                .put("result", JSONObject().put("lines", linesArray))
        val temporary = path.resolveSibling("." + path.fileName + ".part")
        Files.writeString(temporary, root.toString(), StandardCharsets.UTF_8)
        try {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun alignCacheDirectory(): Path = cacheDirectory.resolve("lyrics-align")

    private fun cacheFile(item: PlaybackItem, lines: List<String>): Path =
        alignCacheDirectory().resolve(cacheKey(item, lines) + ".json")

    private fun cacheModelVersion(): String =
        DesktopModels.ALIGNER_ZIPA.version + "+" + DesktopModels.G2P_RENIKUD.version + "+webgpu-v6"

    private fun cacheKey(item: PlaybackItem, lines: List<String>): String {
        val identity =
            cacheModelVersion() + "\u0000" +
                item.metadata.id + "\u0000" +
                (item.metadata.durationHintMs ?: -1L) + "\u0000" +
                lines.joinToString("\n")
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(StandardCharsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private fun isHebrewChar(ch: Char): Boolean = ch in '\u0590'..'\u05FF'

        fun findEspeakExecutable(): Path? {
            val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
            val exeNames = if (isWindows) listOf("espeak-ng.exe", "espeak.exe") else listOf("espeak-ng", "espeak")

            System.getenv("ARCHIVETUNE_ESPEAK_BIN")
                ?.takeIf(String::isNotBlank)
                ?.let(Path::of)
                ?.toAbsolutePath()
                ?.normalize()
                ?.takeIf(Files::isRegularFile)
                ?.let { return it }

            val appDir =
                System.getProperty("archivetune.app.dir")
                    ?.takeIf(String::isNotBlank)
                    ?.let(Path::of)
                    ?.toAbsolutePath()
                    ?.normalize()
            if (appDir != null) {
                for (sub in listOf("espeak-ng", "stem-worker", ".")) {
                    for (name in exeNames) {
                        val candidate = appDir.resolve(sub).resolve(name).normalize()
                        if (Files.isRegularFile(candidate)) return candidate
                    }
                }
            }

            if (isWindows) {
                for (programFiles in listOfNotNull(System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)"))) {
                    for (name in exeNames) {
                        val candidate = Path.of(programFiles, "eSpeak NG", name)
                        if (Files.isRegularFile(candidate)) return candidate
                    }
                }
            }

            val pathEnv = System.getenv("PATH").orEmpty()
            val sep = java.io.File.pathSeparatorChar
            for (dir in pathEnv.split(sep)) {
                if (dir.isBlank()) continue
                for (name in exeNames) {
                    val candidate = runCatching { Path.of(dir, name) }.getOrNull()
                    if (candidate != null && Files.isRegularFile(candidate)) return candidate
                }
            }
            return null
        }
    }
}

private fun CoroutineScope.stopAlignProcessOnCancellation(process: Process): Job =
    launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            stopAlignProcess(process)
        }
    }

private fun stopAlignProcess(process: Process) {
    if (process.isAlive) {
        runCatching { process.destroy() }
        runCatching { if (process.isAlive) process.destroyForcibly() }
    }
}
