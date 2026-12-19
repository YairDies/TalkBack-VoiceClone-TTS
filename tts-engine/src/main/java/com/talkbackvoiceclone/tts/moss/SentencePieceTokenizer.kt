// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts.moss

import java.io.File
import java.text.Normalizer
import java.util.PriorityQueue

/**
 * Minimal SentencePiece BPE tokenizer for the MOSS-TTS-Nano tokenizer.model.
 *
 * The app needs arbitrary text on-device without a JNI SentencePiece dependency. This
 * parses the protobuf model directly (pieces, scores, types, normalizer flags) and runs
 * the same BPE merge agenda as SentencePiece: normalized UTF-8 characters form the
 * initial symbols, adjacent symbols are merged by the vocabulary score of their
 * concatenation (highest score first, lowest position on ties), and unknown characters
 * fall back to byte tokens. NFKC normalization, whitespace collapsing, the dummy prefix
 * and reserved/control token handling match the reference tokenizer closely.
 *
 * The resulting IDs were verified against the reference Python SentencePiece processor
 * for the upstream demo prompts and several English/Chinese sentences.
 */
class SentencePieceTokenizer(modelFile: File) {
    private data class Piece(val id: Int, val piece: String, val score: Float, val type: Int)

    private val pieces = ArrayList<Piece>()
    private var addDummyPrefix = true
    private var removeExtraWhitespaces = true
    private var escapeWhitespaces = true

    private val normalPieces = HashMap<String, Piece>()
    private val byteTokenIds = IntArray(256) { -1 }

    val vocabSize: Int get() = pieces.size

    init {
        parse(modelFile.readBytes())
        for (p in pieces) {
            when (p.type) {
                TYPE_NORMAL -> normalPieces[p.piece] = p
                TYPE_BYTE -> parseBytePiece(p.piece)?.let { byteTokenIds[it] = p.id }
            }
        }
        require(normalPieces.isNotEmpty()) { "tokenizer.model has no normal pieces" }
    }

    private class Symbol(var piece: String, var prev: Int, var next: Int)

    private class Pair(val left: Int, val right: Int, val size: Int, val score: Float)

    fun encode(text: String): IntArray {
        if (text.isEmpty()) return IntArray(0)
        val normalized = normalize(text)
        if (normalized.isEmpty()) return IntArray(0)
        var escaped = if (escapeWhitespaces) normalized.replace(' ', '\u2581') else normalized
        if (addDummyPrefix) escaped = "\u2581" + escaped

        val codePoints = escaped.codePoints().toArray()
        if (codePoints.isEmpty()) return IntArray(0)
        val symbols = ArrayList<Symbol>(codePoints.size)
        for (i in codePoints.indices) {
            symbols.add(
                Symbol(
                    String(Character.toChars(codePoints[i])),
                    if (i == 0) -1 else i - 1,
                    if (i == codePoints.lastIndex) -1 else i + 1,
                ),
            )
        }

        val agenda = PriorityQueue<Pair> { a, b ->
            val byScore = b.score.compareTo(a.score) // higher score first
            if (byScore != 0) byScore else a.left.compareTo(b.left)
        }
        fun addPair(left: Int, right: Int) {
            if (left < 0 || right < 0) return
            val a = symbols[left].piece
            val b = symbols[right].piece
            if (a.isEmpty() || b.isEmpty()) return
            val merged = a + b
            val piece = normalPieces[merged] ?: return
            agenda.add(Pair(left, right, merged.length, piece.score))
        }
        for (i in 0 until symbols.size - 1) addPair(i, i + 1)

        while (agenda.isNotEmpty()) {
            val top = agenda.poll() ?: break
            val left = top.left
            val right = top.right
            if (left < 0 || right < 0 || left >= symbols.size || right >= symbols.size) continue
            val leftSym = symbols[left]
            val rightSym = symbols[right]
            if (leftSym.piece.isEmpty() || rightSym.piece.isEmpty()) continue
            val merged = leftSym.piece + rightSym.piece
            if (merged.length != top.size) continue
            if (normalPieces[merged] == null) continue

            leftSym.piece = merged
            leftSym.next = rightSym.next
            if (rightSym.next >= 0 && rightSym.next < symbols.size) symbols[rightSym.next].prev = left
            rightSym.piece = ""
            addPair(leftSym.prev, left)
            addPair(left, leftSym.next)
        }

        val ids = ArrayList<Int>()
        var index = 0
        while (index >= 0 && index < symbols.size) {
            val piece = symbols[index].piece
            if (piece.isNotEmpty()) {
                val normal = normalPieces[piece]
                if (normal != null) {
                    ids.add(normal.id)
                } else {
                    val bytes = piece.toByteArray(Charsets.UTF_8)
                    var allBytes = bytes.isNotEmpty()
                    for (b in bytes) if (byteTokenIds[b.toInt() and 0xFF] < 0) allBytes = false
                    if (allBytes) {
                        for (b in bytes) ids.add(byteTokenIds[b.toInt() and 0xFF])
                    } else {
                        ids.add(UNK_ID)
                    }
                }
            }
            index = symbols[index].next
        }
        return ids.toIntArray()
    }

    /** NFKC + whitespace collapsing + trim, matching SentencePiece's nmt_nfkc behavior closely. */
    private fun normalize(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val sb = StringBuilder(nfkc.length)
        var lastWasSpace = false
        for (ch in nfkc) {
            val isSpace = Character.isWhitespace(ch) || Character.isSpaceChar(ch)
            if (isSpace) {
                if (!lastWasSpace && sb.isNotEmpty()) {
                    sb.append(' ')
                    lastWasSpace = true
                }
            } else {
                sb.append(ch)
                lastWasSpace = false
            }
        }
        var out = sb.toString()
        if (removeExtraWhitespaces) out = out.trimEnd()
        return out
    }

    private fun parseBytePiece(piece: String): Int? {
        if (!piece.startsWith("<0x") || !piece.endsWith(">")) return null
        return piece.substring(3, piece.length - 1).toIntOrNull(16)
    }

    // ---- minimal protobuf wire parsing ----

    private class ProtoReader(private val data: ByteArray) {
        var pos = 0
        fun hasRemaining() = pos < data.size
        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) break
                shift += 7
                if (shift > 63) error("invalid varint")
            }
            return result
        }
        fun readTag(): Int = readVarint().toInt()
        fun readFixed32(): Float {
            val v = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return Float.fromBits(v)
        }
        fun readBytes(): ByteArray {
            val len = readVarint().toInt()
            require(len >= 0 && pos + len <= data.size) { "truncated protobuf" }
            val out = data.copyOfRange(pos, pos + len)
            pos += len
            return out
        }
        fun readString(): String = String(readBytes(), Charsets.UTF_8)
        fun skip(wire: Int) {
            when (wire) {
                WIRE_VARINT -> readVarint()
                WIRE_64BIT -> pos += 8
                WIRE_LENGTH -> {
                    val len = readVarint().toInt()
                    pos += len
                }
                WIRE_32BIT -> pos += 4
                else -> error("unsupported wire type " + wire)
            }
        }
    }

    private fun parse(bytes: ByteArray) {
        val r = ProtoReader(bytes)
        while (r.hasRemaining()) {
            val tag = r.readTag()
            val field = tag ushr 3
            val wire = tag and 7
            when {
                field == 1 && wire == WIRE_LENGTH -> parsePiece(r.readBytes())
                field == 3 && wire == WIRE_LENGTH -> parseNormalizer(r.readBytes())
                else -> r.skip(wire)
            }
        }
        require(pieces.isNotEmpty()) { "tokenizer.model contains no pieces" }
    }

    private fun parsePiece(bytes: ByteArray) {
        val r = ProtoReader(bytes)
        var piece = ""
        var score = 0f
        var type = TYPE_NORMAL
        while (r.hasRemaining()) {
            val tag = r.readTag()
            val field = tag ushr 3
            val wire = tag and 7
            when {
                field == 1 && wire == WIRE_LENGTH -> piece = r.readString()
                field == 2 && wire == WIRE_32BIT -> score = r.readFixed32()
                field == 3 && wire == WIRE_VARINT -> type = r.readVarint().toInt()
                else -> r.skip(wire)
            }
        }
        pieces.add(Piece(pieces.size, piece, score, type))
    }

    private fun parseNormalizer(bytes: ByteArray) {
        val r = ProtoReader(bytes)
        while (r.hasRemaining()) {
            val tag = r.readTag()
            val field = tag ushr 3
            val wire = tag and 7
            when {
                field == 3 && wire == WIRE_VARINT -> addDummyPrefix = r.readVarint() != 0L
                field == 4 && wire == WIRE_VARINT -> removeExtraWhitespaces = r.readVarint() != 0L
                field == 5 && wire == WIRE_VARINT -> escapeWhitespaces = r.readVarint() != 0L
                else -> r.skip(wire)
            }
        }
    }

    private companion object {
        const val TYPE_NORMAL = 1
        const val TYPE_BYTE = 6
        const val UNK_ID = 0
        const val WIRE_VARINT = 0
        const val WIRE_64BIT = 1
        const val WIRE_LENGTH = 2
        const val WIRE_32BIT = 5
    }
}
