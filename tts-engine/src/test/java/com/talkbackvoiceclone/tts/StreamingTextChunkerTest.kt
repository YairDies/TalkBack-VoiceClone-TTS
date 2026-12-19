// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingTextChunkerTest {
    private val perChar: (String) -> Int = { it.length }

    @Test
    fun emptyTextProducesNoChunks() {
        assertTrue(StreamingTextChunker.split("   \n\t ", perChar).isEmpty())
    }

    @Test
    fun shortTextIsOneChunk() {
        assertEquals(listOf("Hola mundo."), StreamingTextChunker.split("  Hola   mundo. ", perChar, 20))
    }

    @Test
    fun sentencesArePackedUpToTheLimit() {
        val text = "Uno dos tres. Cuatro cinco seis. Siete ocho nueve."
        val chunks = StreamingTextChunker.split(text, perChar, 20)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 20 })
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun aLongSentenceFallsBackToClausesAndWords() {
        val text = "palabra ".repeat(30).trim()
        val chunks = StreamingTextChunker.split(text, perChar, 24)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 24 })
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun aSingleHugeWordIsCutWithoutLosingCharacters() {
        val text = "x".repeat(100)
        val chunks = StreamingTextChunker.split(text, perChar, 12)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 12 })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun punctuationIsKeptAtTheEndOfItsChunk() {
        val chunks = StreamingTextChunker.split("Primero. Segundo. Tercero.", perChar, 9)
        assertTrue(chunks.all { it.length <= 9 })
        assertTrue(chunks.any { it.endsWith(".") })
        assertEquals("Primero. Segundo. Tercero.", chunks.joinToString(" "))
    }
}
