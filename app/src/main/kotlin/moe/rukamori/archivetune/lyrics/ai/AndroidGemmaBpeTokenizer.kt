/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets

data class TokenizedSequence(
    val ids: IntArray,
    val startByteOffsets: IntArray,
    val endByteOffsets: IntArray,
)

/**
 * Pure-Kotlin Gemma-style BPE tokenizer compatible with HuggingFace `mmbert-lyrics-v2.tokenizer.json`.
 *
 * Uses a streaming JSON parser + primitive open-addressing merge-rank table (~12 MB) so loading
 * the 256K vocab / 580K merges stays fast and low-memory on Android without building a 34 MB DOM.
 */
class AndroidGemmaBpeTokenizer private constructor(
    private val vocab: HashMap<String, Int>,
    private val byteFallbackIds: IntArray,
    private val mergeKeys: LongArray,
    private val mergeRanks: IntArray,
    private val mergeMask: Int,
    private val bosId: Int,
    private val eosId: Int,
    private val unkId: Int,
    val padId: Int,
) {
    private class Symbol(
        var id: Int,
        var text: String,
        var startByte: Int,
        var endByte: Int,
        var prev: Symbol? = null,
        var next: Symbol? = null,
        var active: Boolean = true,
    )

    fun encode(text: String, maxLength: Int = 384): TokenizedSequence {
        val cap = maxLength.coerceAtLeast(4)
        val outIds = IntArray(cap)
        val outStart = IntArray(cap)
        val outEnd = IntArray(cap)
        var outLen = 0

        // Post-processor: <bos> ... <eos>
        outIds[outLen] = bosId
        outStart[outLen] = 0
        outEnd[outLen] = 0
        outLen++

        val maxBodyTokens = cap - 2 // reserve <bos> and <eos>
        if (text.isNotEmpty() && maxBodyTokens > 0) {
            val chunks = preTokenizeMetaspace(text)
            outer@ for (chunk in chunks) {
                val head = buildInitialSymbols(chunk) ?: continue
                runBpeMerges(head)
                var cur: Symbol? = head
                while (cur != null) {
                    if (cur.active) {
                        if (outLen - 1 >= maxBodyTokens) break@outer
                        outIds[outLen] = cur.id
                        outStart[outLen] = cur.startByte
                        outEnd[outLen] = cur.endByte
                        outLen++
                    }
                    cur = cur.next
                }
            }
        }

        outIds[outLen] = eosId
        outStart[outLen] = 0
        outEnd[outLen] = 0
        outLen++

        return TokenizedSequence(
            ids = outIds.copyOf(outLen),
            startByteOffsets = outStart.copyOf(outLen),
            endByteOffsets = outEnd.copyOf(outLen),
        )
    }

    private data class PreTokenChunk(
        val text: String,
        val charByteStarts: IntArray,
        val charByteEnds: IntArray,
    )

    /**
     * Exact equivalent of:
     * 1. Normalizer: Replace(" " -> "▁")
     * 2. PreTokenizer: Metaspace(replacement='▁', prepend_scheme='always', split=true)
     * while preserving exact UTF-8 byte offsets into the original [text].
     */
    private fun preTokenizeMetaspace(text: String): List<PreTokenChunk> {
        val n = text.length
        val normChars = CharArray(n + 1)
        val normStarts = IntArray(n + 1)
        val normEnds = IntArray(n + 1)
        var normLen = 0

        val startsWithSpaceOrMeta = text[0] == ' ' || text[0] == METASPACE
        if (!startsWithSpaceOrMeta) {
            normChars[normLen] = METASPACE
            normStarts[normLen] = 0
            normEnds[normLen] = 0
            normLen++
        }

        var utf8BytePos = 0
        var i = 0
        while (i < n) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            val utf8Len = utf8Length(cp)
            val nextBytePos = utf8BytePos + utf8Len
            if (charCount == 1) {
                val ch = text[i]
                normChars[normLen] = if (ch == ' ') METASPACE else ch
                normStarts[normLen] = utf8BytePos
                normEnds[normLen] = nextBytePos
                normLen++
            } else {
                // Surrogate pair: store both UTF-16 code units with the full code point's byte span.
                normChars[normLen] = text[i]
                normStarts[normLen] = utf8BytePos
                normEnds[normLen] = nextBytePos
                normLen++
                normChars[normLen] = text[i + 1]
                normStarts[normLen] = utf8BytePos
                normEnds[normLen] = nextBytePos
                normLen++
            }
            utf8BytePos = nextBytePos
            i += charCount
        }

        val chunks = ArrayList<PreTokenChunk>()
        var chunkStart = 0
        for (pos in 1 until normLen) {
            if (normChars[pos] == METASPACE) {
                chunks += PreTokenChunk(
                    text = String(normChars, chunkStart, pos - chunkStart),
                    charByteStarts = normStarts.copyOfRange(chunkStart, pos),
                    charByteEnds = normEnds.copyOfRange(chunkStart, pos),
                )
                chunkStart = pos
            }
        }
        if (chunkStart < normLen) {
            chunks += PreTokenChunk(
                text = String(normChars, chunkStart, normLen - chunkStart),
                charByteStarts = normStarts.copyOfRange(chunkStart, normLen),
                charByteEnds = normEnds.copyOfRange(chunkStart, normLen),
            )
        }
        return chunks
    }

    private fun buildInitialSymbols(chunk: PreTokenChunk): Symbol? {
        val text = chunk.text
        var head: Symbol? = null
        var tail: Symbol? = null

        fun append(sym: Symbol) {
            if (head == null) {
                head = sym
                tail = sym
            } else {
                tail!!.next = sym
                sym.prev = tail
                tail = sym
            }
        }

        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val cc = Character.charCount(cp)
            val piece = text.substring(i, i + cc)
            val sByte = chunk.charByteStarts[i]
            val eByte = chunk.charByteEnds[i]
            val directId = vocab[piece]
            if (directId != null) {
                append(Symbol(id = directId, text = piece, startByte = sByte, endByte = eByte))
            } else {
                // Byte fallback: emit <0xXX> tokens for the UTF-8 encoding of this code point
                val utf8 = piece.toByteArray(StandardCharsets.UTF_8)
                for (bIdx in utf8.indices) {
                    val b = utf8[bIdx].toInt() and 0xFF
                    val fallbackId = byteFallbackIds[b]
                    val tokId = if (fallbackId >= 0) fallbackId else unkId
                    val tokText = if (fallbackId >= 0) byteTokenName(b) else "<unk>"
                    val bStart = (sByte + bIdx).coerceAtMost(eByte)
                    val bEnd = (bStart + 1).coerceAtMost(eByte)
                    append(Symbol(id = tokId, text = tokText, startByte = bStart, endByte = bEnd))
                }
            }
            i += cc
        }
        return head
    }

    private fun runBpeMerges(head: Symbol) {
        while (true) {
            var bestRank = Int.MAX_VALUE
            var bestLeft: Symbol? = null
            var cur: Symbol? = head
            while (cur != null) {
                val nxt = cur.next
                if (nxt != null) {
                    val rank = lookupMergeRank(cur.id, nxt.id)
                    if (rank < bestRank) {
                        bestRank = rank
                        bestLeft = cur
                    }
                }
                cur = nxt
            }
            val target = bestLeft ?: break
            val right = target.next ?: break
            val mergedText = target.text + right.text
            val mergedId = vocab[mergedText] ?: break

            // Merge ALL adjacent non-overlapping occurrences of (target.id, right.id) in one pass
            val leftId = target.id
            val rightId = right.id
            var scan: Symbol? = target
            while (scan != null) {
                val nxt = scan.next
                if (nxt != null && scan.id == leftId && nxt.id == rightId) {
                    scan.id = mergedId
                    scan.text = mergedText
                    // Preserve original byte span; synthetic leading ▁ has [0, 0) so take right's start if empty.
                    if (scan.startByte == scan.endByte && nxt.endByte > nxt.startByte) {
                        scan.startByte = nxt.startByte
                    }
                    scan.endByte = maxOf(scan.endByte, nxt.endByte)
                    nxt.active = false
                    val after = nxt.next
                    scan.next = after
                    after?.prev = scan
                }
                scan = scan.next
            }
        }
    }

    private fun lookupMergeRank(leftId: Int, rightId: Int): Int {
        val key = packPair(leftId, rightId)
        var slot = mix64(key).toInt() and mergeMask
        while (true) {
            val k = mergeKeys[slot]
            if (k == EMPTY_KEY) return Int.MAX_VALUE
            if (k == key) return mergeRanks[slot]
            slot = (slot + 1) and mergeMask
        }
    }

    companion object {
        private const val METASPACE = '\u2581'
        private const val EMPTY_KEY = -1L

        private fun packPair(a: Int, b: Int): Long =
            (a.toLong() shl 32) or (b.toLong() and 0xFFFF_FFFFL)

        private fun mix64(z0: Long): Long {
            var z = z0
            z = (z xor (z ushr 33)) * -0xae502812aa7333L
            z = (z xor (z ushr 33)) * -0x3b314601e57a13adL
            return z xor (z ushr 33)
        }

        private fun utf8Length(cp: Int): Int =
            when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }

        private fun byteTokenName(b: Int): String {
            val hex = "0123456789ABCDEF"
            return "<0x${hex[(b ushr 4) and 0xF]}${hex[b and 0xF]}>"
        }

        fun fromFile(file: File): AndroidGemmaBpeTokenizer =
            BufferedReader(InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8), 256 * 1024).use {
                fromReader(it)
            }

        internal fun fromReader(reader: Reader): AndroidGemmaBpeTokenizer {
            val scanner = StreamingJsonScanner(reader)
            val vocab = HashMap<String, Int>(300_000, 0.75f)
            // Primitive growing LongArray avoids ~600K boxed java.lang.Long allocations (~24 MB GC churn).
            var rawMergePairs = LongArray(600_000)
            var rawMergeCount = 0

            scanner.expect('{')
            while (!scanner.tryConsume('}')) {
                val topKey = scanner.readString()
                scanner.expect(':')
                if (topKey == "model") {
                    scanner.expect('{')
                    while (!scanner.tryConsume('}')) {
                        val modelKey = scanner.readString()
                        scanner.expect(':')
                        when (modelKey) {
                            "vocab" -> {
                                scanner.expect('{')
                                while (!scanner.tryConsume('}')) {
                                    val tok = scanner.readString()
                                    scanner.expect(':')
                                    val id = scanner.readInt()
                                    vocab[tok] = id
                                    scanner.tryConsume(',')
                                }
                            }
                            "merges" -> {
                                scanner.expect('[')
                                while (!scanner.tryConsume(']')) {
                                    val c = scanner.peekNonWs()
                                    val left: String
                                    val right: String
                                    if (c == '[') {
                                        scanner.expect('[')
                                        left = scanner.readString()
                                        scanner.expect(',')
                                        right = scanner.readString()
                                        scanner.expect(']')
                                    } else {
                                        val pair = scanner.readString()
                                        val sp = pair.indexOf(' ')
                                        if (sp > 0) {
                                            left = pair.substring(0, sp)
                                            right = pair.substring(sp + 1)
                                        } else {
                                            left = ""
                                            right = ""
                                        }
                                    }
                                    val lid = vocab[left]
                                    val rid = vocab[right]
                                    if (lid != null && rid != null) {
                                        if (rawMergeCount == rawMergePairs.size) {
                                            rawMergePairs = rawMergePairs.copyOf(rawMergePairs.size + (rawMergePairs.size ushr 1))
                                        }
                                        rawMergePairs[rawMergeCount++] = packPair(lid, rid)
                                    }
                                    scanner.tryConsume(',')
                                }
                            }
                            else -> scanner.skipValue()
                        }
                        scanner.tryConsume(',')
                    }
                } else {
                    scanner.skipValue()
                }
                scanner.tryConsume(',')
            }

            // Build primitive open-addressing hash table for merges (load factor <= 0.6)
            var tableSize = 16
            val minNeeded = ((rawMergeCount * 10L) / 6L).toInt().coerceAtLeast(16)
            while (tableSize < minNeeded) tableSize = tableSize shl 1
            val mask = tableSize - 1
            val keys = LongArray(tableSize) { EMPTY_KEY }
            val ranks = IntArray(tableSize) { Int.MAX_VALUE }
            for (rank in 0 until rawMergeCount) {
                val key = rawMergePairs[rank]
                var slot = mix64(key).toInt() and mask
                while (keys[slot] != EMPTY_KEY && keys[slot] != key) {
                    slot = (slot + 1) and mask
                }
                if (keys[slot] == EMPTY_KEY) {
                    keys[slot] = key
                    ranks[slot] = rank
                }
            }

            val byteIds = IntArray(256) { b -> vocab[byteTokenName(b)] ?: -1 }
            val padId = vocab["<pad>"] ?: 0
            val eosId = vocab["<eos>"] ?: 1
            val bosId = vocab["<bos>"] ?: 2
            val unkId = vocab["<unk>"] ?: 3

            return AndroidGemmaBpeTokenizer(
                vocab = vocab,
                byteFallbackIds = byteIds,
                mergeKeys = keys,
                mergeRanks = ranks,
                mergeMask = mask,
                bosId = bosId,
                eosId = eosId,
                unkId = unkId,
                padId = padId,
            )
        }
    }

    /** Minimal, zero-allocation-friendly streaming JSON scanner for HuggingFace tokenizer.json. */
    private class StreamingJsonScanner(private val reader: Reader) {
        private val buf = CharArray(65536)
        private var pos = 0
        private var limit = 0
        private val strBuf = StringBuilder(64)

        private fun nextChar(): Int {
            if (pos >= limit) {
                limit = reader.read(buf)
                pos = 0
                if (limit <= 0) return -1
            }
            return buf[pos++].code
        }

        private fun peekChar(): Int {
            if (pos >= limit) {
                limit = reader.read(buf)
                pos = 0
                if (limit <= 0) return -1
            }
            return buf[pos].code
        }

        fun peekNonWs(): Char {
            while (true) {
                val c = peekChar()
                if (c < 0) error("Unexpected EOF in tokenizer JSON")
                if (c != ' '.code && c != '\t'.code && c != '\r'.code && c != '\n'.code) {
                    return c.toChar()
                }
                pos++
            }
        }

        fun expect(expected: Char) {
            val c = peekNonWs()
            if (c != expected) error("Expected '$expected' but found '$c' in tokenizer JSON")
            pos++
        }

        fun tryConsume(expected: Char): Boolean {
            val c = peekNonWs()
            if (c == expected) {
                pos++
                return true
            }
            return false
        }

        fun readString(): String {
            expect('"')
            strBuf.setLength(0)
            while (true) {
                val c = nextChar()
                if (c < 0) error("Unterminated string in tokenizer JSON")
                if (c == '"'.code) return strBuf.toString()
                if (c == '\\'.code) {
                    when (val esc = nextChar()) {
                        '"'.code -> strBuf.append('"')
                        '\\'.code -> strBuf.append('\\')
                        '/'.code -> strBuf.append('/')
                        'b'.code -> strBuf.append('\b')
                        'f'.code -> strBuf.append('\u000C')
                        'n'.code -> strBuf.append('\n')
                        'r'.code -> strBuf.append('\r')
                        't'.code -> strBuf.append('\t')
                        'u'.code -> {
                            var code = 0
                            repeat(4) {
                                val h = nextChar()
                                val digit = when (h) {
                                    in '0'.code..'9'.code -> h - '0'.code
                                    in 'a'.code..'f'.code -> h - 'a'.code + 10
                                    in 'A'.code..'F'.code -> h - 'A'.code + 10
                                    else -> error("Invalid hex escape in tokenizer JSON")
                                }
                                code = (code shl 4) or digit
                            }
                            strBuf.append(code.toChar())
                        }
                        else -> strBuf.append(esc.toChar())
                    }
                } else {
                    strBuf.append(c.toChar())
                }
            }
        }

        fun readInt(): Int {
            var c = peekNonWs()
            var neg = false
            if (c == '-') {
                neg = true
                pos++
                c = peekChar().toChar()
            }
            var value = 0
            while (true) {
                val ch = peekChar()
                if (ch in '0'.code..'9'.code) {
                    value = value * 10 + (ch - '0'.code)
                    pos++
                } else {
                    break
                }
            }
            return if (neg) -value else value
        }

        fun skipValue() {
            when (peekNonWs()) {
                '"' -> readString()
                '{' -> {
                    pos++
                    while (!tryConsume('}')) {
                        readString()
                        expect(':')
                        skipValue()
                        tryConsume(',')
                    }
                }
                '[' -> {
                    pos++
                    while (!tryConsume(']')) {
                        skipValue()
                        tryConsume(',')
                    }
                }
                else -> {
                    while (true) {
                        val c = peekChar()
                        if (c < 0 || c == ','.code || c == '}'.code || c == ']'.code ||
                            c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code
                        ) {
                            break
                        }
                        pos++
                    }
                }
            }
        }
    }
}
