package io.bigmoeonedge.app

import io.bigmoeonedge.app.voice.speakable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DarkProof voice: a reply's Markdown as the text read aloud, in chunks under the TTS input cap. */
class VoiceTextTest {
    @Test
    fun markdownIsStripped() {
        val md = "# Title\n\n**Bold** and _it_ with `code`.\n> quoted line\n\n```kotlin\nval x = 1\n```\nSee [the docs](https://example.com/a) or https://example.com/b now."
        val text = speakable(md).joinToString(" ")
        assertEquals("Title Bold and it with code. quoted line val x = 1 See the docs or now.", text)
        for (mark in listOf("#", "*", "_", ">", "`", "http", "](")) assertFalse(mark, text.contains(mark))
    }

    @Test
    fun blankIsNothing() {
        assertTrue(speakable("").isEmpty())
        assertTrue(speakable("  \n```\n```\n ** ").isEmpty())
    }

    @Test
    fun longTextIsChunkedUnderTheCap() {
        val sentence = "This is one sentence of a long answer that goes on for a while. "
        val chunks = speakable(sentence.repeat(200))
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length < 3500 && it.isNotBlank() })
        assertTrue(chunks.all { it.endsWith(".") })
        // A single run-on "sentence" past the cap is cut too.
        val runOn = speakable("word ".repeat(2000))
        assertTrue(runOn.size > 1)
        assertTrue(runOn.all { it.length < 3500 })
    }
}
