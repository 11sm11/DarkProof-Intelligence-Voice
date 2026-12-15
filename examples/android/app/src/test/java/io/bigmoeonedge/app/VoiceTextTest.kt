package io.bigmoeonedge.app

import io.bigmoeonedge.app.voice.speakable
import io.bigmoeonedge.app.voice.streamCut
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

    @Test
    fun streamCutWaitsForTenWordsThenTakesFinishedSentences() {
        val a = "Sure. Here is a short answer for you, and then more"
        // First chunk: not 10 words at "Sure." and not at the comma (9 words), so nothing yet.
        assertEquals(0, streamCut("Sure. Here is a short answer for you, and", 0, true))
        val cut = streamCut(a + " words follow. And", 0, true)
        assertEquals("Sure. Here is a short answer for you, and then more words follow. ", (a + " words follow. And").substring(0, cut))
        // Later chunks: every finished sentence, not the open one.
        val t = "One. Two three. Four fi"
        assertEquals("One. Two three. ", t.substring(0, streamCut(t, 0, false)))
        assertEquals(t.length - 7, streamCut(t, 0, false))
        // Nothing new: unchanged. A decimal point is not a sentence end.
        assertEquals(5, streamCut("A 3.5 b", 5, false))
        assertEquals(0, streamCut("It is 3.5 meters", 0, false))
    }

    @Test
    fun streamCutKeepsOutOfAnOpenFence() {
        val open = "Here is code:\n```kotlin\nval x = 1. val y = 2.\nfoo bar. baz"
        val cut = streamCut(open, 0, false)
        assertEquals("Here is code:", open.substring(0, cut).trim())
        // Inside the fence and nothing before it left: wait.
        assertEquals(cut, streamCut(open, cut, false))
        // Closed: the rest can be read.
        val closed = open + "\n```\nDone. Next"
        assertEquals(closed.length - 4, streamCut(closed, cut, false))
    }
}
