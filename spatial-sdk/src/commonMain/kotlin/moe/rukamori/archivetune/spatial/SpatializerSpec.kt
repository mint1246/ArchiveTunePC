/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.spatial

/**
 * Pinned R2 release metadata for MobileSpatialNet v3 streaming weights.
 * Hosted alongside ArchiveTune's other on-device models under `models/manifest.json`.
 */
object SpatializerModelSpec {
    const val ID: String = "spatializer"
    const val MANIFEST_KEY: String = "spatializer"
    const val VERSION: String = "mobile-spatialnet-v3-stream-v1"
    const val FILE: String = "mobile-spatialnet-v3-stream.nsm"
    const val SIZE: Long = 347_130L
    const val SHA256: String = "e5f4fde94a8ecc39772061e6729e91a6739c511df7ed8d540a186c2d2704f92e"

    const val ONNX_ASSET_KEY: String = "onnx"
    const val ONNX_FILE: String = "mobile-spatialnet-v3-fp32.onnx"
    const val ONNX_SIZE: Long = 1_027_297L
    const val ONNX_SHA256: String = "e2a1f0fae70c422eba501f7faec77b29657f85993137ad373e24225aa81b55e5"

    const val MANIFEST_URL: String = "https://pub-90881360725b42cab24caebe4e55fa2d.r2.dev/models/manifest.json"
    const val MODEL_URL: String = "https://pub-90881360725b42cab24caebe4e55fa2d.r2.dev/models/$FILE"
    const val MODEL_PATH_ENV: String = "ARCHIVETUNE_SPATIALIZER_MODEL"

    const val DEFAULT_SAMPLE_RATE: Int = 48_000
    const val N_FFT: Int = 1024
    const val HOP_LENGTH: Int = 512
}

/**
 * Runtime configuration for the streaming 3D neural spatializer.
 *
 * @property enabled Master on/off toggle (smoothly crossfades live without stopping playback).
 * @property autoMode When true, probes candidate `(stageWidth, externalize)` profiles on each song's
 *           live FOA stream and locks onto the clean config that best achieves the requested spatial
 *           difference for that track (adapts automatically to mono-heavy vs already-wide masters).
 * @property strength Desired spatial difference / intensity in `0.0..1.0`:
 *           `0.25` Subtle, `0.50` Balanced, `0.70` Wide 3D, `1.00` Max 3D.
 */
data class SpatializerSettings(
    val enabled: Boolean = false,
    val autoMode: Boolean = true,
    val strength: Float = 0.70f,
) {
    fun normalized(): SpatializerSettings =
        copy(strength = strength.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0.70f)

    /** Manual-mode FOA side width multiplier [1.10..3.40]. */
    fun stageWidth(): Float = 1.10f + normalized().strength * 2.30f

    /** Manual-mode flat-spectrum Schroeder early-reflection externalization [0.14..0.40]. */
    fun externalize(): Float = 0.14f + normalized().strength * 0.26f

    /**
     * Auto-mode target binaural L/R correlation based on requested diff strength:
     *   strength=0.0 -> 0.62 (subtle air)
     *   strength=0.5 -> 0.37 (balanced wide)
     *   strength=0.7 -> 0.27 (crisp wide 3D sweet spot)
     *   strength=1.0 -> 0.13 (maximum clean out-of-head 3D width)
     */
    fun targetCorrelation(): Float = (0.62f - normalized().strength * 0.49f).coerceIn(0.12f, 0.65f)

    companion object {
        const val PREF_ENABLED_KEY: String = "spatialAudioEnabled"
        const val PREF_AUTO_MODE_KEY: String = "spatialAudioAutoMode"
        const val PREF_STRENGTH_KEY: String = "spatialAudioStrength"
    }
}

enum class SpatializerModelStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    READY,
    ERROR,
}

/** Pure-Kotlin SHA-256 implementation for cross-platform (Android / Desktop / iOS) model verification. */
object SpatialSha256 {
    private val K = intArrayOf(
        0x428a2f98, 0x71374491, -0x4a3f0431, -0x164a245b, 0x3956c25b, 0x59f111f1, -0x6dc07d5c, -0x54e3a12b,
        -0x27f85568, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, -0x7f214e02, -0x6423f959, -0x3e640e8c,
        -0x1b64963f, -0x1041b87a, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        -0x67c1aeae, -0x57ce3993, -0x4ffcd838, -0x40a68039, -0x391ff40d, -0x2a586eb9, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, -0x7e3d36d2, -0x6d8dd37b,
        -0x5d40175f, -0x57e599b5, -0x3db47490, -0x3893ae5d, -0x2e6d17e7, -0x2966f9dc, -0x0bf1ca7b, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, -0x7b3787ec, -0x7338fdf8, -0x6f410006, -0x5baf9315, -0x41065c09, -0x398e870e,
    )

    fun hex(data: ByteArray): String {
        val digest = digest(data)
        val chars = CharArray(digest.size * 2)
        val alphabet = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = alphabet[v ushr 4]
            chars[i * 2 + 1] = alphabet[v and 0x0F]
        }
        return chars.concatToString()
    }

    fun digest(data: ByteArray): ByteArray {
        val bitLen = data.size.toLong() * 8L
        val padLen = ((56 - (data.size + 1) % 64) + 64) % 64
        val total = data.size + 1 + padLen + 8
        val padded = ByteArray(total)
        data.copyInto(padded, 0, 0, data.size)
        padded[data.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[total - 8 + i] = ((bitLen ushr (56 - i * 8)) and 0xFFL).toByte()
        }

        var h0 = 0x6a09e667
        var h1 = -0x4498517b
        var h2 = 0x3c6ef372
        var h3 = -0x5ab00ac6
        var h4 = 0x510e527f
        var h5 = -0x64fa9774
        var h6 = 0x1f83d9ab
        var h7 = 0x5be0cd19
        val w = IntArray(64)

        var offset = 0
        while (offset < total) {
            for (i in 0 until 16) {
                val base = offset + i * 4
                w[i] = ((padded[base].toInt() and 0xFF) shl 24) or
                    ((padded[base + 1].toInt() and 0xFF) shl 16) or
                    ((padded[base + 2].toInt() and 0xFF) shl 8) or
                    (padded[base + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7
            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = h + s1 + ch + K[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                h = g
                g = f
                f = e
                e = d + t1
                d = c
                c = b
                b = a
                a = t1 + t2
            }
            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
            offset += 64
        }

        val out = ByteArray(32)
        val hs = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        for (i in 0 until 8) {
            val v = hs[i]
            out[i * 4] = (v ushr 24).toByte()
            out[i * 4 + 1] = (v ushr 16).toByte()
            out[i * 4 + 2] = (v ushr 8).toByte()
            out[i * 4 + 3] = v.toByte()
        }
        return out
    }
}
