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

    private val processor = StreamingSpatializerProcessor(weights, SAMPLE_RATE).apply {
        applySettings(initialSettings)
    }
    private val closed = AtomicBoolean(false)
    private val outputStarted = AtomicBoolean(false)

    @Volatile
    private var paused = false

    // Circular S16LE byte ring buffer (~400 ms @ 48 kHz stereo = 76,800 bytes)
    private val ringLock = ReentrantLock()
    private val dataAvailable = ringLock.newCondition()
    private val ringCapacity = FRAME_BYTES * (SAMPLE_RATE * 400 / 1000)
    private val ringBuf = ByteArray(ringCapacity)
    private var ringReadPos = 0
    private var ringWritePos = 0
    private var ringSize = 0

    // Reusable hot-path scratch buffers (zero GC allocation per audio callback)
    private var shortScratch = ShortArray(4096)
    private var byteScratch = ByteArray(8192)

    private val rawPcmMedia = object : NonSeekableCallbackMedia(READ_BUFFER_BYTES) {
        override fun onGetSize(): Long = 0L

        override fun onOpen(): Boolean = !closed.get()

        override fun onRead(buffer: ByteArray, bufferSize: Int): Int {
            val alignedMax = (bufferSize / FRAME_BYTES) * FRAME_BYTES
            if (alignedMax <= 0) return 0
            return ringLock.withLock {
                while (!closed.get() && (paused || ringSize < FRAME_BYTES)) {
                    dataAvailable.await(IDLE_WAIT_MS, TimeUnit.MILLISECONDS)
                    if (!closed.get() && (paused || ringSize < FRAME_BYTES)) {
                        // Feed a tiny silence frame so libVLC's rawaud demuxer stays warm across
                        // pauses, seeks, and track switches without closing the audio output.
                        val silenceBytes = minOf(alignedMax, SILENCE_CHUNK_BYTES)
                        buffer.fill(0, 0, silenceBytes)
                        return@withLock silenceBytes
                    }
                }
                if (closed.get()) return@withLock 0

                val toRead = (minOf(alignedMax, ringSize) / FRAME_BYTES) * FRAME_BYTES
                if (toRead <= 0) return@withLock 0
                val firstPart = minOf(toRead, ringCapacity - ringReadPos)
                ringBuf.copyInto(buffer, destinationOffset = 0, startIndex = ringReadPos, endIndex = ringReadPos + firstPart)
                val secondPart = toRead - firstPart
                if (secondPart > 0) {
                    ringBuf.copyInto(buffer, destinationOffset = firstPart, startIndex = 0, endIndex = secondPart)
                }
                ringReadPos = (ringReadPos + toRead) % ringCapacity
                ringSize -= toRead
                toRead
            }
        }

        override fun onClose() = Unit
    }

    fun updateSettings(settings: SpatializerSettings) {
        processor.applySettings(settings)
    }

    fun attachTo(decoderPlayer: MediaPlayer) {
        ensureOutputStarted()
        decoderPlayer.audio().callback("S16N", SAMPLE_RATE, CHANNELS, this, false)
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

        processor.processInterleavedShort(shorts, sampleCount, offsetShorts = 0)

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
        ringLock.withLock { dataAvailable.signalAll() }
    }

    override fun flush(mediaPlayer: MediaPlayer, pts: Long) {
        clearRing()
        processor.reset()
    }

    override fun drain(mediaPlayer: MediaPlayer) = Unit

    override fun setVolume(volume: Float, mute: Boolean) = Unit

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ringLock.withLock {
            ringReadPos = 0
            ringWritePos = 0
            ringSize = 0
            dataAvailable.signalAll()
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
            if (closed.get()) return
            // Non-blocking: if buffer overflows, drop oldest whole frames so decoder clock never stalls
            if (length >= ringCapacity) {
                val keep = (ringCapacity / FRAME_BYTES) * FRAME_BYTES
                val srcStart = length - keep
                src.copyInto(ringBuf, destinationOffset = 0, startIndex = srcStart, endIndex = length)
                ringReadPos = 0
                ringWritePos = keep % ringCapacity
                ringSize = keep
                dataAvailable.signalAll()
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
            dataAvailable.signalAll()
        }
    }

    private fun clearRing() {
        ringLock.withLock {
            ringReadPos = 0
            ringWritePos = 0
            ringSize = 0
            dataAvailable.signalAll()
        }
    }

    companion object {
        const val SAMPLE_RATE: Int = 48_000
        const val CHANNELS: Int = 2
        private const val FRAME_BYTES: Int = CHANNELS * 2
        private const val READ_BUFFER_BYTES: Int = 8192
        private const val SILENCE_CHUNK_BYTES: Int = FRAME_BYTES * 480 // 10 ms @ 48 kHz
        private const val IDLE_WAIT_MS: Long = 10L
        private const val OUTPUT_CACHING_MS: Int = 60
    }
}
