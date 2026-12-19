// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import com.talkbackvoiceclone.tts.audio8.Audio8Engine

/**
 * Splits arbitrary TalkBack text into model-sized pieces without dropping words.
 *
 * Audio8 generation is capped at [MAX_TEXT_TOKENS] tokens per call. Text is first packed by
 * sentence, then by clause, then by word, and only as a last resort inside a single word.
 * The cleaned chunk is exactly what the model receives, so punctuation pauses are kept.
 */
object StreamingTextChunker {
    const val MAX_TEXT_TOKENS = 49

    private val sentenceBreak = Regex("(?<=[.!?;:\u2026])\\s+")
    private val clauseBreak = Regex("(?<=[,;:\u2014])\\s+")
    private val whitespace = Regex("\\s+")

    fun split(
        text: String,
        countTokens: (String) -> Int,
        maxTokens: Int = MAX_TEXT_TOKENS,
    ): List<String> {
        require(maxTokens > 0) { "maxTokens must be positive" }
        val cleaned = Audio8Engine.clean(text)
        if (cleaned.isEmpty()) return emptyList()
        return splitRecursive(cleaned, countTokens, maxTokens)
    }

    private fun splitRecursive(text: String, countTokens: (String) -> Int, maxTokens: Int): List<String> {
        if (countTokens(text) <= maxTokens) return listOf(text)
        for (pattern in listOf(sentenceBreak, clauseBreak, whitespace)) {
            val parts = text.split(pattern).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size > 1) return pack(parts, countTokens, maxTokens)
        }
        return hardSplit(text, countTokens, maxTokens)
    }

    private fun pack(parts: List<String>, countTokens: (String) -> Int, maxTokens: Int): List<String> {
        val out = ArrayList<String>()
        var current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                out.add(current.toString())
                current = StringBuilder()
            }
        }
        for (part in parts) {
            if (countTokens(part) > maxTokens) {
                flush()
                out.addAll(splitRecursive(part, countTokens, maxTokens))
                continue
            }
            val candidate = if (current.isEmpty()) part else current.toString() + " " + part
            if (countTokens(candidate) <= maxTokens) {
                current = StringBuilder(candidate)
            } else {
                flush()
                current = StringBuilder(part)
            }
        }
        flush()
        return out
    }

    /** Splits by Unicode code point, binary-searching the longest prefix that fits. */
    private fun hardSplit(text: String, countTokens: (String) -> Int, maxTokens: Int): List<String> {
        val out = ArrayList<String>()
        var rest = text
        while (rest.isNotEmpty()) {
            if (countTokens(rest) <= maxTokens) {
                out.add(rest)
                break
            }
            val points = rest.codePoints().toArray()
            var lo = 1
            var hi = points.size - 1
            var best = 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val candidate = String(points, 0, mid)
                if (countTokens(candidate) <= maxTokens) {
                    best = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            val cut = String(points, 0, best).length
            out.add(rest.substring(0, cut))
            rest = rest.substring(cut).trimStart()
        }
        return out
    }
}
