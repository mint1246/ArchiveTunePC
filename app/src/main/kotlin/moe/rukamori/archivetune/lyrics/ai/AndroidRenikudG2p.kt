/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import moe.rukamori.archivetune.modelruntime.AndroidOnnxRuntime
import org.json.JSONObject
import java.io.File
import java.nio.LongBuffer

/**
 * In-process ReNikud ONNX Hebrew G2P (`renikud-onnx-v1.onnx`), exact 1-to-1 Kotlin port of
 * `RenikudG2p` in `stem-worker/src/align.rs`.
 */
class AndroidRenikudG2p private constructor(
    private val session: OrtSession,
    private val vocab: Map<String, Long>,
    private val consonantVocab: Map<Int, String>,
    private val vowelVocab: Map<Int, String>,
    private val clsId: Long,
    private val sepId: Long,
    private val unkId: Long,
    private val letterConstraints: Map<Char, IntArray>,
    private val gereshMap: Map<Char, String>,
) : AutoCloseable {
    private val charVocab: Map<Char, Long> =
        HashMap<Char, Long>(vocab.size).apply {
            vocab.forEach { (k, v) -> if (k.length == 1) put(k[0], v) }
        }

    fun phonemize(text: String): String {
        val cleaned = buildString(text.length) {
            for (c in text) {
                if (c in '\u0591'..'\u05C7') continue
                append(
                    when (c) {
                        '׳', '`', '´' -> '\''
                        '״', '“', '”' -> '"'
                        else -> c
                    },
                )
            }
        }
        if (cleaned.isEmpty()) return ""

        val chars = cleaned.toCharArray()
        val seqLen = chars.size + 2
        val ids = LongArray(seqLen)
        ids[0] = clsId
        for (i in chars.indices) {
            ids[i + 1] = charVocab[chars[i]] ?: unkId
        }
        ids[seqLen - 1] = sepId
        val mask = LongArray(seqLen) { 1L }

        val env = OrtEnvironment.getEnvironment()
        val shape = longArrayOf(1L, seqLen.toLong())
        return OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { idsTensor ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape).use { maskTensor ->
                session.run(
                    mapOf(
                        "input_ids" to idsTensor,
                        "attention_mask" to maskTensor,
                    ),
                ).use { outputs ->
                    val cTensor = outputs.get("consonant_logits").orElseThrow() as OnnxTensor
                    val vTensor = outputs.get("vowel_logits").orElseThrow() as OnnxTensor
                    val sTensor = outputs.get("stress_logits").orElseThrow() as OnnxTensor

                    val cClasses = cTensor.info.shape[2].toInt()
                    val vClasses = vTensor.info.shape[2].toInt()
                    val sClasses = sTensor.info.shape[2].toInt()

                    val cBuf = cTensor.floatBuffer
                    val cLogits = FloatArray(cBuf.remaining()).also { cBuf.get(it) }
                    val vBuf = vTensor.floatBuffer
                    val vLogits = FloatArray(vBuf.remaining()).also { vBuf.get(it) }
                    val sBuf = sTensor.floatBuffer
                    val sLogits = FloatArray(sBuf.remaining()).also { sBuf.get(it) }

                    // Stressed character index per whitespace-delimited word
                    val stressed = HashSet<Int>()
                    var i = 0
                    while (i < chars.size) {
                        if (chars[i].isWhitespace()) {
                            i++
                            continue
                        }
                        val start = i
                        while (i < chars.size && !chars[i].isWhitespace()) i++
                        var bestPos = start
                        var bestScore = Float.NEGATIVE_INFINITY
                        for (pos in start until i) {
                            val tokIdx = pos + 1
                            val score = sLogits[tokIdx * sClasses + 1]
                            if (score > bestScore) {
                                bestScore = score
                                bestPos = pos
                            }
                        }
                        stressed.add(bestPos)
                    }

                    val out = StringBuilder(chars.size * 2)
                    for (pos in chars.indices) {
                        val ch = chars[pos]
                        if (!isHebrewChar(ch)) {
                            if (ch != '\'' && ch != '"') out.append(ch)
                            continue
                        }
                        val tokIdx = pos + 1
                        val cBase = tokIdx * cClasses
                        val vBase = tokIdx * vClasses

                        var cid = argmaxSlice(cLogits, cBase, cClasses)
                        val allowed = letterConstraints[ch]
                        if (allowed != null && !allowed.contains(cid)) {
                            var bestCid = cid
                            var bestVal = Float.NEGATIVE_INFINITY
                            for (cand in allowed) {
                                if (cand in 0 until cClasses && cLogits[cBase + cand] > bestVal) {
                                    bestVal = cLogits[cBase + cand]
                                    bestCid = cand
                                }
                            }
                            cid = bestCid
                        }

                        var consonant = consonantVocab[cid] ?: "∅"
                        val gereshC = gereshMap[ch]
                        if (gereshC != null && pos + 1 < chars.size && chars[pos + 1] == '\'') {
                            consonant = gereshC
                        }

                        val vid = argmaxSlice(vLogits, vBase, vClasses)
                        val vowel = vowelVocab[vid] ?: "∅"
                        val isStressed = pos in stressed
                        val wordFinal = pos + 1 >= chars.size || !chars[pos + 1].isLetter()

                        if (ch == 'ח' && wordFinal && vowel == "a") {
                            if (isStressed) out.append('ˈ')
                            out.append("aχ")
                        } else {
                            if (consonant != "∅") out.append(consonant)
                            if (isStressed) out.append('ˈ')
                            if (vowel != "∅") out.append(vowel)
                        }
                    }
                    out.toString()
                }
            }
        }
    }

    /**
     * Batched Hebrew G2P inference (up to 8 inputs per ONNX call, sorted by length to minimize
     * padding), ~3.5x faster than per-line single-item inference on ARM64.
     */
    fun phonemizeBatch(texts: List<String>, maxBatchSize: Int = 8): List<String> {
        if (texts.isEmpty()) return emptyList()
        if (texts.size == 1) return listOf(phonemize(texts[0]))
        val cleanedList =
            texts.map { text ->
                buildString(text.length) {
                    for (c in text) {
                        if (c in '\u0591'..'\u05C7') continue
                        append(
                            when (c) {
                                '\u05F3', '`', '\u00B4' -> '\''
                                '\u05F4', '\u201C', '\u201D' -> '"'
                                else -> c
                            },
                        )
                    }
                }
            }
        val out = Array(texts.size) { "" }
        val nonEmptyIndices = cleanedList.indices.filter { cleanedList[it].isNotEmpty() }.sortedBy { cleanedList[it].length }
        val env = OrtEnvironment.getEnvironment()
        var cursor = 0
        while (cursor < nonEmptyIndices.size) {
            val end = minOf(cursor + maxBatchSize, nonEmptyIndices.size)
            val batchIndices = nonEmptyIndices.subList(cursor, end)
            val bsz = batchIndices.size
            if (bsz == 1) {
                val orig = batchIndices[0]
                out[orig] = phonemize(texts[orig])
                cursor = end
                continue
            }
            val maxChars = batchIndices.maxOf { cleanedList[it].length }
            val seqLen = maxChars + 2
            val ids = LongArray(bsz * seqLen)
            val mask = LongArray(bsz * seqLen)
            for (b in 0 until bsz) {
                val chars = cleanedList[batchIndices[b]]
                val row = b * seqLen
                ids[row] = clsId
                mask[row] = 1L
                for (i in chars.indices) {
                    ids[row + i + 1] = charVocab[chars[i]] ?: unkId
                    mask[row + i + 1] = 1L
                }
                ids[row + chars.length + 1] = sepId
                mask[row + chars.length + 1] = 1L
            }
            val shape = longArrayOf(bsz.toLong(), seqLen.toLong())
            val ok =
                runCatching {
                    OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { idsT ->
                        OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape).use { maskT ->
                            session.run(mapOf("input_ids" to idsT, "attention_mask" to maskT)).use { outputs ->
                                val cT = outputs.get("consonant_logits").orElseThrow() as OnnxTensor
                                val vT = outputs.get("vowel_logits").orElseThrow() as OnnxTensor
                                val sT = outputs.get("stress_logits").orElseThrow() as OnnxTensor
                                val cClasses = cT.info.shape[2].toInt()
                                val vClasses = vT.info.shape[2].toInt()
                                val sClasses = sT.info.shape[2].toInt()
                                val cBuf = cT.floatBuffer; val cLogits = FloatArray(cBuf.remaining()).also { cBuf.get(it) }
                                val vBuf = vT.floatBuffer; val vLogits = FloatArray(vBuf.remaining()).also { vBuf.get(it) }
                                val sBuf = sT.floatBuffer; val sLogits = FloatArray(sBuf.remaining()).also { sBuf.get(it) }

                                for (b in 0 until bsz) {
                                    val origIdx = batchIndices[b]
                                    val chars = cleanedList[origIdx].toCharArray()
                                    val tokOffset = b * seqLen
                                    out[origIdx] =
                                        decodeFromLogits(
                                            chars = chars,
                                            tokOffset = tokOffset,
                                            cLogits = cLogits,
                                            cClasses = cClasses,
                                            vLogits = vLogits,
                                            vClasses = vClasses,
                                            sLogits = sLogits,
                                            sClasses = sClasses,
                                        )
                                }
                            }
                        }
                    }
                    true
                }.getOrDefault(false)
            if (!ok) {
                for (origIdx in batchIndices) out[origIdx] = phonemize(texts[origIdx])
            }
            cursor = end
        }
        return out.toList()
    }

    private fun decodeFromLogits(
        chars: CharArray,
        tokOffset: Int,
        cLogits: FloatArray,
        cClasses: Int,
        vLogits: FloatArray,
        vClasses: Int,
        sLogits: FloatArray,
        sClasses: Int,
    ): String {
        val stressed = HashSet<Int>()
        var i = 0
        while (i < chars.size) {
            if (chars[i].isWhitespace()) { i++; continue }
            val start = i
            while (i < chars.size && !chars[i].isWhitespace()) i++
            var bestPos = start
            var bestScore = Float.NEGATIVE_INFINITY
            for (pos in start until i) {
                val tokIdx = tokOffset + pos + 1
                val score = sLogits[tokIdx * sClasses + 1]
                if (score > bestScore) { bestScore = score; bestPos = pos }
            }
            stressed.add(bestPos)
        }
        val out = StringBuilder(chars.size * 2)
        for (pos in chars.indices) {
            val ch = chars[pos]
            if (!isHebrewChar(ch)) {
                if (ch != '\'' && ch != '"') out.append(ch)
                continue
            }
            val tokIdx = tokOffset + pos + 1
            val cBase = tokIdx * cClasses
            val vBase = tokIdx * vClasses
            var cid = argmaxSlice(cLogits, cBase, cClasses)
            val allowed = letterConstraints[ch]
            if (allowed != null && !allowed.contains(cid)) {
                var bestCid = cid; var bestVal = Float.NEGATIVE_INFINITY
                for (cand in allowed) {
                    if (cand in 0 until cClasses && cLogits[cBase + cand] > bestVal) {
                        bestVal = cLogits[cBase + cand]; bestCid = cand
                    }
                }
                cid = bestCid
            }
            var consonant = consonantVocab[cid] ?: "\u2205"
            val gereshC = gereshMap[ch]
            if (gereshC != null && pos + 1 < chars.size && chars[pos + 1] == '\'') consonant = gereshC
            val vid = argmaxSlice(vLogits, vBase, vClasses)
            val vowel = vowelVocab[vid] ?: "\u2205"
            val isStressed = pos in stressed
            val wordFinal = pos + 1 >= chars.size || !chars[pos + 1].isLetter()
            if (ch == '\u05D7' && wordFinal && vowel == "a") {
                if (isStressed) out.append('\u02C8')
                out.append("a\u03C7")
            } else {
                if (consonant != "\u2205") out.append(consonant)
                if (isStressed) out.append('\u02C8')
                if (vowel != "\u2205") out.append(vowel)
            }
        }
        return out.toString()
    }

    override fun close() {
        runCatching { session.close() }
    }

    companion object {
        fun isHebrewChar(c: Char): Boolean = c in '\u05D0'..'\u05EA'

        fun load(modelFile: File, runtime: AndroidOnnxRuntime): AndroidRenikudG2p {
            val session = runtime.createFastCpuSession(modelFile)
            return try {
                val custom = session.metadata.customMetadata
                val vocabJson = JSONObject(custom["vocab"] ?: error("renikud.onnx missing metadata 'vocab'"))
                val vocab = HashMap<String, Long>(vocabJson.length())
                vocabJson.keys().forEach { k -> vocab[k] = vocabJson.getLong(k) }

                val consJson = JSONObject(custom["consonant_vocab"] ?: error("renikud.onnx missing metadata 'consonant_vocab'"))
                val consonantVocab = HashMap<Int, String>(consJson.length())
                consJson.keys().forEach { k -> k.toIntOrNull()?.let { consonantVocab[it] = consJson.getString(k) } }

                val vowJson = JSONObject(custom["vowel_vocab"] ?: error("renikud.onnx missing metadata 'vowel_vocab'"))
                val vowelVocab = HashMap<Int, String>(vowJson.length())
                vowJson.keys().forEach { k -> k.toIntOrNull()?.let { vowelVocab[it] = vowJson.getString(k) } }

                val clsId = custom["cls_token_id"]?.toLongOrNull() ?: 2L
                val sepId = custom["sep_token_id"]?.toLongOrNull() ?: 3L
                val unkId = vocab["[UNK]"] ?: 0L

                val constraints = HashMap<Char, IntArray>()
                custom["letter_consonant_constraints"]?.let { lcRaw ->
                    val lcJson = JSONObject(lcRaw)
                    lcJson.keys().forEach { k ->
                        val ch = k.firstOrNull() ?: return@forEach
                        val arr = lcJson.getJSONArray(k)
                        constraints[ch] = IntArray(arr.length()) { idx -> arr.getInt(idx) }
                    }
                }

                val geresh = HashMap<Char, String>()
                custom["geresh_map"]?.let { gmRaw ->
                    val gmJson = JSONObject(gmRaw)
                    gmJson.keys().forEach { k ->
                        val ch = k.firstOrNull() ?: return@forEach
                        geresh[ch] = gmJson.getString(k)
                    }
                }

                AndroidRenikudG2p(
                    session = session,
                    vocab = vocab,
                    consonantVocab = consonantVocab,
                    vowelVocab = vowelVocab,
                    clsId = clsId,
                    sepId = sepId,
                    unkId = unkId,
                    letterConstraints = constraints,
                    gereshMap = geresh,
                )
            } catch (error: Throwable) {
                runCatching { session.close() }
                throw error
            }
        }

        private fun argmaxSlice(arr: FloatArray, offset: Int, len: Int): Int {
            var bestIdx = 0
            var bestVal = Float.NEGATIVE_INFINITY
            for (i in 0 until len) {
                val v = arr[offset + i]
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = i
                }
            }
            return bestIdx
        }
    }
}

/**
 * Lightweight multilingual IPA phonemizer for Android (when desktop libespeak-ng is absent).
 * Handles spoken digits, common English words/digraphs, Japanese Kana, Korean Hangul, Cyrillic,
 * and Latin diacritics so ZIPA CTC alignment gets clean IPA phoneme sequences.
 */
object AndroidMultilingualG2p {
    private val DIGIT_WORDS = mapOf(
        '0' to "ziɹoʊ",
        '1' to "wʌn",
        '2' to "tu",
        '3' to "θɹi",
        '4' to "fɔɹ",
        '5' to "faɪv",
        '6' to "sɪks",
        '7' to "sɛvən",
        '8' to "eɪt",
        '9' to "naɪn",
    )

    private val COMMON_ENGLISH_IPA = mapOf(
        "the" to "ðə", "a" to "ə", "an" to "æn", "i" to "aɪ", "you" to "ju", "your" to "jɔɹ",
        "you're" to "jʊɹ", "me" to "mi", "my" to "maɪ", "we" to "wi", "our" to "aʊɹ",
        "they" to "ðeɪ", "their" to "ðɛɹ", "he" to "hi", "she" to "ʃi", "it" to "ɪt",
        "to" to "tu", "too" to "tu", "two" to "tu", "of" to "ʌv", "off" to "ɔf",
        "in" to "ɪn", "on" to "ɑn", "for" to "fɔɹ", "with" to "wɪθ", "is" to "ɪz",
        "are" to "ɑɹ", "was" to "wʌz", "were" to "wɜɹ", "be" to "bi", "been" to "bɪn",
        "have" to "hæv", "has" to "hæz", "do" to "du", "don't" to "doʊnt", "can" to "kæn",
        "can't" to "kænt", "won't" to "woʊnt", "not" to "nɑt", "no" to "noʊ", "know" to "noʊ",
        "now" to "naʊ", "how" to "haʊ", "who" to "hu", "what" to "wʌt", "where" to "wɛɹ",
        "when" to "wɛn", "why" to "waɪ", "one" to "wʌn", "all" to "ɔl", "love" to "lʌv",
        "like" to "laɪk", "light" to "laɪt", "night" to "naɪt", "right" to "ɹaɪt",
        "time" to "taɪm", "life" to "laɪf", "eye" to "aɪ", "eyes" to "aɪz", "heart" to "hɑɹt",
        "through" to "θɹu", "though" to "ðoʊ", "thought" to "θɔt", "would" to "wʊd",
        "could" to "kʊd", "should" to "ʃʊd", "come" to "kʌm", "some" to "sʌm", "done" to "dʌn",
        "here" to "hɪɹ", "there" to "ðɛɹ", "yeah" to "jæ", "oh" to "oʊ", "uh" to "ʌ",
    )

    private val CYRILLIC_IPA = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "je", 'ё' to "jo",
        'ж' to "ʒ", 'з' to "z", 'и' to "i", 'й' to "j", 'к' to "k", 'л' to "l", 'м' to "m",
        'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "x", 'ц' to "ts", 'ч' to "tʃ", 'ш' to "ʃ", 'щ' to "ʃtʃ",
        'ы' to "ɨ", 'э' to "e", 'ю' to "ju", 'я' to "ja",
    )

    private val KANA_IPA = mapOf(
        'あ' to "a", 'い' to "i", 'う' to "ɯ", 'え' to "e", 'お' to "o",
        'か' to "ka", 'き' to "ki", 'く' to "kɯ", 'け' to "ke", 'こ' to "ko",
        'さ' to "sa", 'し' to "ɕi", 'す' to "sɯ", 'せ' to "se", 'そ' to "so",
        'た' to "ta", 'ち' to "tɕi", 'つ' to "tsɯ", 'て' to "te", 'と' to "to",
        'な' to "na", 'に' to "ni", 'ぬ' to "nɯ", 'ね' to "ne", 'の' to "no",
        'は' to "ha", 'ひ' to "hi", 'ふ' to "ɸɯ", 'へ' to "he", 'ほ' to "ho",
        'ま' to "ma", 'み' to "mi", 'む' to "mɯ", 'め' to "me", 'も' to "mo",
        'や' to "ja", 'ゆ' to "jɯ", 'よ' to "jo",
        'ら' to "ɾa", 'り' to "ɾi", 'る' to "ɾɯ", 'れ' to "ɾe", 'ろ' to "ɾo",
        'わ' to "wa", 'を' to "o", 'ん' to "n",
        'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gɯ", 'げ' to "ge", 'ご' to "go",
        'ざ' to "za", 'じ' to "dʑi", 'ず' to "zɯ", 'ぜ' to "ze", 'ぞ' to "zo",
        'だ' to "da", 'ぢ' to "dʑi", 'づ' to "zɯ", 'で' to "de", 'ど' to "do",
        'ば' to "ba", 'び' to "bi", 'ぶ' to "bɯ", 'べ' to "be", 'ぼ' to "bo",
        'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pɯ", 'ぺ' to "pe", 'ぽ' to "po",
    )

    private val HANGUL_INITIALS = arrayOf(
        "g", "k", "n", "d", "t", "ɾ", "m", "b", "p", "s", "s", "", "dʑ", "tɕ", "tɕ", "k", "t", "p", "h",
    )
    private val HANGUL_MEDIALS = arrayOf(
        "a", "ɛ", "ja", "jɛ", "ʌ", "e", "jʌ", "je", "o", "wa", "wɛ", "we", "jo", "u", "wʌ", "we", "wi", "ju", "ɯ", "ɯi", "i",
    )
    private val HANGUL_FINALS = arrayOf(
        "", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "p", "l", "l", "p", "l", "m", "p", "p", "t", "t", "ŋ", "t", "t", "k", "t", "p", "t",
    )

    fun phonemizeWord(word: String): String {
        val norm = AndroidCtcDualVocalAligner.normalizeWordForG2p(word).trim()
        if (norm.isEmpty()) return ""
        val parts = norm.split(Regex("\\s+")).filter(String::isNotEmpty)
        if (parts.size > 1) {
            return parts.joinToString(" ") { phonemizeSingle(it) }
        }
        return phonemizeSingle(norm)
    }

    private fun phonemizeSingle(raw: String): String {
        val lower = raw.lowercase().trim { !it.isLetterOrDigit() && it != '\'' }
        if (lower.isEmpty()) return ""
        COMMON_ENGLISH_IPA[lower]?.let { return it }

        val out = StringBuilder(lower.length * 2)
        var i = 0
        while (i < lower.length) {
            val ch = lower[i]
            val next = lower.getOrNull(i + 1)
            val next2 = lower.getOrNull(i + 2)
            when {
                ch in '0'..'9' -> {
                    DIGIT_WORDS[ch]?.let { out.append(it) }
                    i++
                }
                ch in '\uAC00'..'\uD7A3' -> {
                    val code = ch.code - 0xAC00
                    val l = code / 588
                    val v = (code % 588) / 28
                    val t = code % 28
                    out.append(HANGUL_INITIALS[l]).append(HANGUL_MEDIALS[v]).append(HANGUL_FINALS[t])
                    i++
                }
                ch in '\u30A1'..'\u30F6' -> {
                    val hira = (ch.code - 0x60).toChar()
                    out.append(KANA_IPA[hira] ?: hira)
                    i++
                }
                ch in '\u3041'..'\u3096' -> {
                    out.append(KANA_IPA[ch] ?: ch)
                    i++
                }
                ch in '\u0400'..'\u04FF' -> {
                    out.append(CYRILLIC_IPA[ch] ?: "")
                    i++
                }
                // English / Latin digraphs & trigraphs
                ch == 't' && next == 'i' && next2 == 'o' && lower.getOrNull(i + 3) == 'n' -> {
                    out.append("ʃən"); i += 4
                }
                ch == 't' && next == 'h' -> { out.append("θ"); i += 2 }
                ch == 's' && next == 'h' -> { out.append("ʃ"); i += 2 }
                ch == 'c' && next == 'h' -> { out.append("tʃ"); i += 2 }
                ch == 'p' && next == 'h' -> { out.append("f"); i += 2 }
                ch == 'n' && next == 'g' -> { out.append("ŋ"); i += 2 }
                ch == 'c' && next == 'k' -> { out.append("k"); i += 2 }
                ch == 'w' && next == 'h' -> { out.append("w"); i += 2 }
                ch == 'q' && next == 'u' -> { out.append("kw"); i += 2 }
                ch == 'g' && next == 'h' -> { i += 2 } // silent gh in English (night, light, high)
                ch == 'e' && next == 'e' -> { out.append("i"); i += 2 }
                ch == 'e' && next == 'a' -> { out.append("i"); i += 2 }
                ch == 'o' && next == 'o' -> { out.append("u"); i += 2 }
                ch == 'o' && next == 'u' -> { out.append("aʊ"); i += 2 }
                ch == 'o' && next == 'w' -> { out.append("oʊ"); i += 2 }
                ch == 'a' && next == 'i' -> { out.append("eɪ"); i += 2 }
                ch == 'a' && next == 'y' -> { out.append("eɪ"); i += 2 }
                ch == 'o' && next == 'i' -> { out.append("ɔɪ"); i += 2 }
                ch == 'o' && next == 'y' -> { out.append("ɔɪ"); i += 2 }
                ch == 'a' && next == 'w' -> { out.append("ɔ"); i += 2 }
                ch == 'e' && i == lower.lastIndex && lower.length > 2 -> { i++ } // silent trailing e
                ch == 'c' -> {
                    out.append(if (next == 'e' || next == 'i' || next == 'y') "s" else "k")
                    i++
                }
                ch == 'j' -> { out.append("dʒ"); i++ }
                ch == 'r' -> { out.append("ɹ"); i++ }
                ch == 'x' -> { out.append("ks"); i++ }
                ch == 'y' -> { out.append(if (i == 0) "j" else "i"); i++ }
                ch == 'a' -> { out.append("æ"); i++ }
                ch == 'e' -> { out.append("ɛ"); i++ }
                ch == 'i' -> { out.append("ɪ"); i++ }
                ch == 'o' -> { out.append("ɑ"); i++ }
                ch == 'u' -> { out.append("ʌ"); i++ }
                ch in 'a'..'z' -> { out.append(ch); i++ }
                ch in "áàâäãå" -> { out.append('a'); i++ }
                ch in "éèêë" -> { out.append('e'); i++ }
                ch in "íìîï" -> { out.append('i'); i++ }
                ch in "óòôöõ" -> { out.append('o'); i++ }
                ch in "úùûü" -> { out.append('u'); i++ }
                ch == 'ñ' -> { out.append("nj"); i++ }
                ch == 'ç' -> { out.append('s'); i++ }
                else -> i++
            }
        }
        return out.toString().ifEmpty { lower }
    }
}
