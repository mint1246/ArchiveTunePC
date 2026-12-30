/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.playback.desktop

import com.sun.jna.Pointer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level
import java.util.logging.Logger
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import moe.rukamori.archivetune.spatial.SpatializerModelWeights
import moe.rukamori.archivetune.spatial.SpatializerSettings
import moe.rukamori.archivetune.spatial.StreamingSpatializerProcessor
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.callback.AudioCallback

/**
 * Live streaming VLCJ [AudioCallback] that processes libVLC's decoded 48 kHz stereo PCM chunks
 * through [StreamingSpatializerProcessor] in real time (~10.7 ms hop, zero full-song download)
 * and writes directly to a low-latency Java Sound [SourceDataLine].
 *
 * Fully GraalVM Native Image compatible (pure Kotlin DSP + standard JDK `javax.sound.sampled`).
 */
internal class VlcjSpatialAudioOutput(
    weights: SpatializerModelWeights,
    initialSettings: SpatializerSettings,
    private val logger: Logger = Logger.getLogger(VlcjSpatialAudioOutput::class.java.name),
) : AudioCallback, AutoCloseable {
    private val processor = StreamingSpatializerProcessor(weights, SAMPLE_RATE).apply {
        applySettings(initialSettings)
    }
    private val lineLock = Any()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var volumeLinear: Float = 1f

    @Volatile
    private var muted: Boolean = false

    private var line: SourceDataLine? = null
    private var lineUnavailable = false
    private var shortScratch = ShortArray(4096)
    private var byteScratch = ByteArray(8192)

    fun updateSettings(settings: SpatializerSettings) {
        processor.applySettings(settings)
    }

    fun attachTo(mediaPlayer: MediaPlayer) {
        mediaPlayer.audio().callback("S16N", SAMPLE_RATE, CHANNELS, this, true)
    }

    override fun play(mediaPlayer: MediaPlayer, samples: Pointer, sampleCount: Int, pts: Long) {
        if (closed.get() || sampleCount <= 0) return
        val totalShorts = sampleCount * CHANNELS
        if (shortScratch.size < totalShorts) {
            shortScratch = ShortArray(totalShorts)
        }
        val shorts = shortScratch
        samples.read(0L, shorts, 0, totalShorts)

        processor.processInterleavedShort(shorts, sampleCount, offsetShorts = 0)

        val gain = if (muted) 0f else volumeLinear.coerceIn(0f, 1.5f)
        val totalBytes = totalShorts * 2
        if (byteScratch.size < totalBytes) {
            byteScratch = ByteArray(totalBytes)
        }
        val bytes = byteScratch
        if (kotlin.math.abs(gain - 1f) < 1e-4f) {
            for (i in 0 until totalShorts) {
                val s = shorts[i].toInt()
                val bi = i shl 1
                bytes[bi] = (s and 0xFF).toByte()
                bytes[bi + 1] = ((s ushr 8) and 0xFF).toByte()
            }
        } else {
            for (i in 0 until totalShorts) {
                val scaled = (shorts[i].toFloat() * gain).toInt().coerceIn(-32768, 32767)
                val bi = i shl 1
                bytes[bi] = (scaled and 0xFF).toByte()
                bytes[bi + 1] = ((scaled ushr 8) and 0xFF).toByte()
            }
        }

        val activeLine = ensureLine() ?: return
        try {
            if (!activeLine.isRunning) {
                activeLine.start()
            }
            activeLine.write(bytes, 0, totalBytes)
        } catch (error: Throwable) {
            if (!closed.get()) {
                logger.log(Level.FINE, "Spatial audio output write failed", error)
            }
        }
    }

    override fun pause(mediaPlayer: MediaPlayer, pts: Long) {
        synchronized(lineLock) {
            runCatching { line?.stop() }
        }
    }

    override fun resume(mediaPlayer: MediaPlayer, pts: Long) {
        synchronized(lineLock) {
            if (!closed.get()) {
                runCatching { line?.start() }
            }
        }
    }

    override fun flush(mediaPlayer: MediaPlayer, pts: Long) {
        synchronized(lineLock) {
            runCatching { line?.flush() }
        }
        processor.reset()
    }

    override fun drain(mediaPlayer: MediaPlayer) {
        synchronized(lineLock) {
            runCatching { line?.drain() }
        }
    }

    override fun setVolume(volume: Float, mute: Boolean) {
        volumeLinear = volume.takeIf(Float::isFinite)?.coerceIn(0f, 1.5f) ?: 1f
        muted = mute
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lineLock) {
            val existing = line
            line = null
            if (existing != null) {
                runCatching { existing.stop() }
                runCatching { existing.flush() }
                runCatching { existing.close() }
            }
        }
    }

    private fun ensureLine(): SourceDataLine? {
        if (closed.get() || lineUnavailable) return null
        line?.let { return it }
        return synchronized(lineLock) {
            if (closed.get() || lineUnavailable) return null
            line?.let { return it }
            try {
                val format = AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    SAMPLE_RATE.toFloat(),
                    16,
                    CHANNELS,
                    CHANNELS * 2,
                    SAMPLE_RATE.toFloat(),
                    false, // little-endian S16N
                )
                val info = DataLine.Info(SourceDataLine::class.java, format)
                val opened = AudioSystem.getLine(info) as SourceDataLine
                // ~96 ms output ring buffer for low latency + jitter immunity
                val bufferBytes = (SAMPLE_RATE * CHANNELS * 2 * 96) / 1000
                opened.open(format, bufferBytes)
                opened.start()
                line = opened
                opened
            } catch (error: Throwable) {
                lineUnavailable = true
                logger.log(Level.WARNING, "Could not open desktop audio line for neural spatializer", error)
                null
            }
        }
    }

    companion object {
        const val SAMPLE_RATE: Int = 48_000
        const val CHANNELS: Int = 2
    }
}
