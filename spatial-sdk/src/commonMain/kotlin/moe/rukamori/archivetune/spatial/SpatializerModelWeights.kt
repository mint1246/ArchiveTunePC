/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.spatial

/**
 * Immutable, thread-safe weight bundle parsed from the R2-hosted `NSM1` binary format
 * (`mobile-spatialnet-v3-stream.nsm`). One loaded instance can be shared across all players.
 */
class SpatializerModelWeights private constructor(
    val nFft: Int,
    val hopLength: Int,
    val trainedSampleRate: Int,
    val nErb: Int,
    val hiddenChannels: Int,
    val numBlocks: Int,
    val rnnHidden: Int,
    val rnnLayers: Int,
    val gruSubbands: Int,
    val wideYExpansion: Boolean,
    val smoothK: Int,
    val energyClamp: Boolean,
    val maxDirectGain: Float,
    val maxDiffuseGain: Float,
    val maxYBoost: Float,
    val maxYDecorr: Float,
    val energyClampRatio: Float,
    val defaultStageWidth: Float,
    internal val inConvW: FloatArray,
    internal val inConvB: FloatArray,
    internal val inNormW: FloatArray,
    internal val inNormB: FloatArray,
    internal val blocks: List<ErbBlockWeights>,
    internal val erbMixNormW: FloatArray,
    internal val erbMixNormB: FloatArray,
    internal val erbMixFc1W: FloatArray,
    internal val erbMixFc1B: FloatArray,
    internal val erbMixFc2W: FloatArray,
    internal val erbMixFc2B: FloatArray,
    internal val gruInConvW: FloatArray,
    internal val gruInConvB: FloatArray,
    internal val gruInNormW: FloatArray,
    internal val gruInNormB: FloatArray,
    internal val gruProjInW: FloatArray,
    internal val gruProjInB: FloatArray,
    internal val gruWih: FloatArray,
    internal val gruWhh: FloatArray,
    internal val gruBih: FloatArray,
    internal val gruBhh: FloatArray,
    internal val gruProjOutW: FloatArray,
    internal val gruProjOutB: FloatArray,
    internal val gruOutConvW: FloatArray,
    internal val gruOutConvB: FloatArray,
    internal val gruOutNormW: FloatArray,
    internal val gruOutNormB: FloatArray,
    internal val csr0W: FloatArray,
    internal val csr0B: FloatArray,
    internal val csr1NormW: FloatArray,
    internal val csr1NormB: FloatArray,
    internal val csr3W: FloatArray,
    internal val csr3B: FloatArray,
    internal val smoothW: FloatArray?,
) {
    internal class ErbBlockWeights(
        val dilationT: Int,
        val gamma: FloatArray,
        val dwW: FloatArray,
        val dwB: FloatArray,
        val normW: FloatArray,
        val normB: FloatArray,
        val pw1W: FloatArray,
        val pw1B: FloatArray,
        val pw2W: FloatArray,
        val pw2B: FloatArray,
    )

    val numHeadChannels: Int = if (wideYExpansion) 8 else 6

    companion object {
        fun parse(bytes: ByteArray): SpatializerModelWeights {
            val reader = BinaryReader(bytes)
            val m0 = reader.readU8()
            val m1 = reader.readU8()
            val m2 = reader.readU8()
            val m3 = reader.readU8()
            require(m0 == 'N'.code && m1 == 'S'.code && m2 == 'M'.code && m3 == '1'.code) {
                "Invalid spatializer model header (expected NSM1)"
            }
            val version = reader.readU32()
            require(version == 1) { "Unsupported NSM1 format version: $version" }

            val nFft = reader.readU32()
            val hopLength = reader.readU32()
            val trainedSampleRate = reader.readU32()
            val nErb = reader.readU32()
            val hiddenChannels = reader.readU32()
            val numBlocks = reader.readU32()
            val rnnHidden = reader.readU32()
            val rnnLayers = reader.readU32()
            val gruSubbands = reader.readU32()
            val wideYExpansion = reader.readU32() != 0
            val smoothK = reader.readU32()
            val energyClamp = reader.readU32() != 0

            val maxDirectGain = reader.readF32()
            val maxDiffuseGain = reader.readF32()
            val maxYBoost = reader.readF32()
            val maxYDecorr = reader.readF32()
            val energyClampRatio = reader.readF32()
            val defaultStageWidth = reader.readF32()

            val numTensors = reader.readU32()
            val tensors = HashMap<String, FloatArray>(numTensors * 2)
            for (i in 0 until numTensors) {
                val nameLen = reader.readU16()
                val name = reader.readUtf8(nameLen)
                val dtypeCode = reader.readU8()
                val ndim = reader.readU8()
                var count = 1
                for (d in 0 until ndim) {
                    count *= reader.readU32()
                }
                val byteLen = reader.readU32()
                val arr = when (dtypeCode) {
                    0 -> {
                        require(byteLen == count * 4) { "Tensor $name fp32 size mismatch" }
                        FloatArray(count) { reader.readF32() }
                    }
                    1 -> {
                        require(byteLen == count * 2) { "Tensor $name fp16 size mismatch" }
                        FloatArray(count) { fp16ToFloat(reader.readU16()) }
                    }
                    else -> error("Unsupported tensor dtype $dtypeCode for $name")
                }
                tensors[name] = arr
            }

            fun req(name: String): FloatArray =
                tensors[name] ?: error("Missing spatializer tensor '$name'")

            val blocks = List(numBlocks) { i ->
                val p = "erb_blocks.$i"
                ErbBlockWeights(
                    dilationT = 1 shl (i % 3),
                    gamma = req("$p.gamma"),
                    dwW = req("$p.dw.conv.weight"),
                    dwB = req("$p.dw.conv.bias"),
                    normW = req("$p.norm.weight"),
                    normB = req("$p.norm.bias"),
                    pw1W = req("$p.pw1.weight"),
                    pw1B = req("$p.pw1.bias"),
                    pw2W = req("$p.pw2.weight"),
                    pw2B = req("$p.pw2.bias"),
                )
            }

            return SpatializerModelWeights(
                nFft = nFft,
                hopLength = hopLength,
                trainedSampleRate = trainedSampleRate,
                nErb = nErb,
                hiddenChannels = hiddenChannels,
                numBlocks = numBlocks,
                rnnHidden = rnnHidden,
                rnnLayers = rnnLayers,
                gruSubbands = gruSubbands,
                wideYExpansion = wideYExpansion,
                smoothK = smoothK,
                energyClamp = energyClamp,
                maxDirectGain = maxDirectGain,
                maxDiffuseGain = maxDiffuseGain,
                maxYBoost = maxYBoost,
                maxYDecorr = maxYDecorr,
                energyClampRatio = energyClampRatio,
                defaultStageWidth = defaultStageWidth,
                inConvW = req("in_conv.0.conv.weight"),
                inConvB = req("in_conv.0.conv.bias"),
                inNormW = req("in_conv.1.weight"),
                inNormB = req("in_conv.1.bias"),
                blocks = blocks,
                erbMixNormW = req("erb_mix_norm.weight"),
                erbMixNormB = req("erb_mix_norm.bias"),
                erbMixFc1W = req("erb_mix_fc1.weight"),
                erbMixFc1B = req("erb_mix_fc1.bias"),
                erbMixFc2W = req("erb_mix_fc2.weight"),
                erbMixFc2B = req("erb_mix_fc2.bias"),
                gruInConvW = req("gru_in_conv.0.weight"),
                gruInConvB = req("gru_in_conv.0.bias"),
                gruInNormW = req("gru_in_conv.1.weight"),
                gruInNormB = req("gru_in_conv.1.bias"),
                gruProjInW = req("gru_proj_in.weight"),
                gruProjInB = req("gru_proj_in.bias"),
                gruWih = req("bot_gru.weight_ih_l0"),
                gruWhh = req("bot_gru.weight_hh_l0"),
                gruBih = req("bot_gru.bias_ih_l0"),
                gruBhh = req("bot_gru.bias_hh_l0"),
                gruProjOutW = req("gru_proj_out.weight"),
                gruProjOutB = req("gru_proj_out.bias"),
                gruOutConvW = req("gru_out_conv.0.weight"),
                gruOutConvB = req("gru_out_conv.0.bias"),
                gruOutNormW = req("gru_out_conv.1.weight"),
                gruOutNormB = req("gru_out_conv.1.bias"),
                csr0W = req("csr_head.0.conv.weight"),
                csr0B = req("csr_head.0.conv.bias"),
                csr1NormW = req("csr_head.1.weight"),
                csr1NormB = req("csr_head.1.bias"),
                csr3W = req("csr_head.3.conv.weight"),
                csr3B = req("csr_head.3.conv.bias"),
                smoothW = if (smoothK > 1) req("smooth_conv.weight") else null,
            )
        }

        private fun fp16ToFloat(bits: Int): Float {
            val sign = (bits ushr 15) and 0x1
            val exp = (bits ushr 10) and 0x1F
            val mant = bits and 0x3FF
            val fBits = when (exp) {
                0 -> {
                    if (mant == 0) {
                        sign shl 31
                    } else {
                        var m = mant
                        var e = -14
                        while ((m and 0x400) == 0) {
                            m = m shl 1
                            e--
                        }
                        m = m and 0x3FF
                        (sign shl 31) or ((e + 127) shl 23) or (m shl 13)
                    }
                }
                31 -> (sign shl 31) or (0xFF shl 23) or (mant shl 13)
                else -> (sign shl 31) or ((exp - 15 + 127) shl 23) or (mant shl 13)
            }
            return Float.fromBits(fBits)
        }
    }

    private class BinaryReader(private val data: ByteArray) {
        private var pos = 0

        fun readU8(): Int {
            check(pos < data.size) { "Unexpected EOF" }
            return data[pos++].toInt() and 0xFF
        }

        fun readU16(): Int {
            val b0 = readU8()
            val b1 = readU8()
            return b0 or (b1 shl 8)
        }

        fun readU32(): Int {
            val b0 = readU8()
            val b1 = readU8()
            val b2 = readU8()
            val b3 = readU8()
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun readF32(): Float = Float.fromBits(readU32())

        fun readUtf8(len: Int): String {
            check(pos + len <= data.size) { "Unexpected EOF reading string" }
            val s = data.decodeToString(pos, pos + len)
            pos += len
            return s
        }
    }
}
