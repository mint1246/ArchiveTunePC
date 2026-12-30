/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.playback.desktop

import com.sun.jna.Pointer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.concurrent.withLock
import moe.rukamori.archivetune.spatial.SpatializerModelWeights
import moe.rukamori.archivetune.spatial.SpatializerSettings
import moe.rukamori.archivetune.spatial.StreamingSpatializerProcessor
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.media.callback.nonseekable.NonSeekableCallbackMedia
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.callback.AudioCallback

/**
 * Live streaming VLCJ [AudioCallback] that processes libVLC's decoded 48 kHz stereo PCM chunks
 * through [StreamingSpatializerProcessor] in real time (~10.7 ms hop, zero full-song download)
 * and outputs directly through a native libVLC `rawaud` [MediaPlayer] on the same
 * [MediaPlayerFactory].
 *
 * Why a libVLC `rawaud` output player instead of `javax.sound.sampled`:
 *   - Works identically inside GraalVM Native Image (SubstrateVM omits `libjsound` mixer providers).
 *   - Uses native OS audio backends automatically (WASAPI/DirectSound on Windows, PipeWire/PulseAudio
 *     on Linux, CoreAudio on macOS).
 *   - Preserves ArchiveTune's audio output device selector, VLC equalizer, and volume controls.
 */
internal class VlcjSpatialAudioOutput(
    factory: MediaPlayerFactory,
    weights: SpatializerModelWeights,
    initialSettings: SpatializerSettings,
    private val logger: Logger = Logger.getLogger(VlcjSpatialAudioOutput::class.java.name),
) : AudioCallback, AutoCloseable {
    val outputPlayer: MediaPlayer = factory.mediaPlayers().newMediaPlayer()

    private val processorLock = Any()
    private val processor = StreamingSpatializerProcessor(weights, SAMPLE_RATE).apply {
        applySettings(initialSettings)
    }
    private val closed = AtomicBoolean(false)
    private val outputStarted = AtomicBoolean(false)

    @Volatile
    private var paused = false

    // Circular S16LE byte ring buffer (1.5 s capacity @ 48 kHz stereo = 288,000 bytes)
    // Backpressure keeps steady-state fill around ~260-320 ms so amem demux bursts never
    // overflow and rawaud never starves, while keeping seekbar/lyrics tightly synced.
    private val ringLock = ReentrantLock()
    private val dataAvailable = ringLock.newCondition()
    private val spaceAvailable = ringLock.newCondition()
    private val ringCapacity = FRAME_BYTES * (SAMPLE_RATE * 1500 / 1000)
    private val highWaterBytes = FRAME_BYTES * (SAMPLE_RATE * 320 / 1000)
    private val ringBuf = ByteArray(ringCapacity)
    private var ringReadPos = 0
    private var ringWritePos = 0
    private var ringSize = 0
    private var clearGeneration = 0L

    // Single monotonic 48 kHz output clock for rawaud (paces both music and idle silence at 1.000x)
    private var clockOriginNanos = 0L
    private var clockEmittedFrames = 0L

    // Reusable hot-path scratch buffers (zero GC allocation per audio callback)
    private var shortScratch = ShortArray(4096)
    private var byteScratch = ByteArray(8192)

    private val rawPcmMedia = object : NonSeekableCallbackMedia(READ_BUFFER_BYTES) {
        override fun onGetSize(): Long = 0L

        override fun onOpen(): Boolean = !closed.get()

        override fun onRead(buffer: ByteArray, bufferSize: Int): Int {
            val alignedMax = (bufferSize / FRAME_BYTES) * FRAME_BYTES
            if (alignedMax <= 0) return 0
            val chunkBytes = minOf(alignedMax, CHUNK_BYTES)
            return ringLock.withLock {
                while (!closed.get()) {
                    val now = System.nanoTime()
                    if (clockOriginNanos == 0L) {
                        clockOriginNanos = now
                        clockEmittedFrames = 0L
                    }
                    val dueNanos = clockOriginNanos + (clockEmittedFrames * 1_000_000_000L) / SAMPLE_RATE
                    val waitNs = dueNanos - now
                    if (waitNs > 0L) {
                        // Sleep until the exact wall-clock deadline for this chunk so rawaud
                        // receives a rock-steady 48,000 Hz stream (never bursty, never early).
                        dataAvailable.awaitNanos(waitNs)
                        continue
                    }
                    // If the OS stalled us by > 250 ms, re-anchor the clock rather than bursting to catch up.
                    if (-waitNs > MAX_CLOCK_LAG_NS) {
                        clockOriginNanos = now
                        clockEmittedFrames = 0L
                    }

                    if (!paused && ringSize >= FRAME_BYTES) {
                        val toRead = (minOf(chunkBytes, ringSize) / FRAME_BYTES) * FRAME_BYTES
                        val firstPart = minOf(toRead, ringCapacity - ringReadPos)
                        ringBuf.copyInto(
                            buffer,
                            destinationOffset = 0,
                            startIndex = ringReadPos,
                            endIndex = ringReadPos + firstPart,
                        )
                        val secondPart = toRead - firstPart
                        if (secondPart > 0) {
                            ringBuf.copyInto(
                                buffer,
                                destinationOffset = firstPart,
                                startIndex = 0,
                                endIndex = secondPart,
                            )
                        }
                        ringReadPos = (ringReadPos + toRead) % ringCapacity
                        ringSize -= toRead
                        clockEmittedFrames += (toRead / FRAME_BYTES).toLong()
                        spaceAvailable.signalAll()
                        return@withLock toRead
                    }

                    // Paused or idle between tracks: emit one paced 20 ms silence chunk.
                    buffer.fill(0, 0, chunkBytes)
                    clockEmittedFrames += (chunkBytes / FRAME_BYTES).toLong()
                    return@withLock chunkBytes
                }
                0
            }
        }

        override fun onClose() = Unit
    }

    fun updateSettings(settings: SpatializerSettings) {
        synchronized(processorLock) {
            processor.applySettings(settings)
        }
    }

    fun attachTo(decoderPlayer: MediaPlayer) {
        warmUpProcessor()
        ensureOutputStarted()
        decoderPlayer.audio().callback("S16N", SAMPLE_RATE, CHANNELS, this, false)
    }

    private fun warmUpProcessor() {
        // Run a short silent burst through the DSP/NN pipeline before opening the live audio
        // clock so JVM JIT compiles the hot FFT/Conv/HRIR loops ahead of frame 0.
        synchronized(processorLock) {
            val warmupBlock = ShortArray(1024 * CHANNELS)
            repeat(64) {
                processor.processInterleavedShort(warmupBlock, 1024, offsetShorts = 0)
            }
            processor.reset()
        }
    }

    override fun play(mediaPlayer: MediaPlayer, samples: Pointer, sampleCount: Int, pts: Long) {
        if (closed.get() || sampleCount <= 0) return
        paused = false

        val totalShorts = sampleCount * CHANNELS
        if (shortScratch.size < totalShorts) {
            shortScratch = ShortArray(totalShorts)
        }
        val shorts = shortScratch
        samples.read(0L, shorts, 0, totalShorts)

        synchronized(processorLock) {
            processor.processInterleavedShort(shorts, sampleCount, offsetShorts = 0)
        }

        val totalBytes = totalShorts * 2
        if (byteScratch.size < totalBytes) {
            byteScratch = ByteArray(totalBytes)
        }
        val bytes = byteScratch
        for (i in 0 until totalShorts) {
            val s = shorts[i].toInt()
            val bi = i shl 1
            bytes[bi] = (s and 0xFF).toByte()
            bytes[bi + 1] = ((s ushr 8) and 0xFF).toByte()
        }

        enqueueRingBytes(bytes, totalBytes)
    }

    override fun pause(mediaPlayer: MediaPlayer, pts: Long) {
        paused = true
        clearRing()
    }

    override fun resume(mediaPlayer: MediaPlayer, pts: Long) {
        paused = false
        ringLock.withLock {
            dataAvailable.signalAll()
            spaceAvailable.signalAll()
        }
    }

    override fun flush(mediaPlayer: MediaPlayer, pts: Long) {
        clearRing()
        synchronized(processorLock) {
            processor.reset()
        }
    }

    override fun drain(mediaPlayer: MediaPlayer) = Unit

    override fun setVolume(volume: Float, mute: Boolean) = Unit

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ringLock.withLock {
            ringReadPos = 0
            ringWritePos = 0
            ringSize = 0
            clearGeneration++
            dataAvailable.signalAll()
            spaceAvailable.signalAll()
        }
        runCatching { outputPlayer.controls().stop() }
        runCatching { outputPlayer.media().reset() }
        runCatching { outputPlayer.release() }
    }

    private fun ensureOutputStarted() {
        if (closed.get()) return
        if (!outputStarted.compareAndSet(false, true)) return
        try {
            val started = outputPlayer.media().play(
                rawPcmMedia,
                ":demux=rawaud",
                ":rawaud-channels=$CHANNELS",
                ":rawaud-samplerate=$SAMPLE_RATE",
                ":rawaud-fourcc=s16l",
                ":live-caching=$OUTPUT_CACHING_MS",
                ":file-caching=$OUTPUT_CACHING_MS",
                ":no-video",
            )
            if (!started) {
                outputStarted.set(false)
                logger.warning("Failed to start libVLC rawaud output player for neural spatializer")
            }
        } catch (error: Throwable) {
            outputStarted.set(false)
            logger.log(Level.WARNING, "Failed to start libVLC rawaud output player for neural spatializer", error)
        }
    }

    private fun enqueueRingBytes(src: ByteArray, length: Int) {
        ringLock.withLock {
            if (closed.get() || paused) return
            val myGen = clearGeneration
            val deadlineNs = System.nanoTime() + MAX_BACKPRESSURE_WAIT_NS
            // Backpressure like a real audio hardware buffer: pace libVLC's amem bursts to
            // real-time without dropping audio, waking immediately on pause, flush, or close.
            while (!closed.get() && !paused && clearGeneration == myGen && ringSize + length > highWaterBytes) {
                val remaining = deadlineNs - System.nanoTime()
                if (remaining <= 0L) break
                spaceAvailable.awaitNanos(minOf(remaining, 25_000_000L))
            }
            if (closed.get() || paused || clearGeneration != myGen) return

            if (length >= ringCapacity) {
                val keep = (ringCapacity / FRAME_BYTES) * FRAME_BYTES
                val srcStart = length - keep
                src.copyInto(ringBuf, destinationOffset = 0, startIndex = srcStart, endIndex = length)
                ringReadPos = 0
                ringWritePos = keep % ringCapacity
                ringSize = keep
                return
            }
            val overflow = (ringSize + length) - ringCapacity
            if (overflow > 0) {
                val drop = ((overflow + FRAME_BYTES - 1) / FRAME_BYTES) * FRAME_BYTES
                ringReadPos = (ringReadPos + drop) % ringCapacity
                ringSize = (ringSize - drop).coerceAtLeast(0)
            }
            val firstPart = minOf(length, ringCapacity - ringWritePos)
            src.copyInto(ringBuf, destinationOffset = ringWritePos, startIndex = 0, endIndex = firstPart)
            val secondPart = length - firstPart
            if (secondPart > 0) {
                src.copyInto(ringBuf, destinationOffset = 0, startIndex = firstPart, endIndex = length)
            }
            ringWritePos = (ringWritePos + length) % ringCapacity
            ringSize += length
        }
    }

    private fun clearRing() {
        ringLock.withLock {
            ringReadPos = 0
            ringWritePos = 0
            ringSize = 0
            clearGeneration++
            dataAvailable.signalAll()
            spaceAvailable.signalAll()
        }
    }

    companion object {
        const val SAMPLE_RATE: Int = 48_000
        const val CHANNELS: Int = 2
        private const val FRAME_BYTES: Int = CHANNELS * 2
        private const val READ_BUFFER_BYTES: Int = 8192
        private const val CHUNK_BYTES: Int = FRAME_BYTES * 960 // 20 ms @ 48 kHz
        private const val MAX_CLOCK_LAG_NS: Long = 250_000_000L
        private const val MAX_BACKPRESSURE_WAIT_NS: Long = 600_000_000L
        private const val OUTPUT_CACHING_MS: Int = 250
    }
}
