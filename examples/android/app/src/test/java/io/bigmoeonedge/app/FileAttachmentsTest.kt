package io.bigmoeonedge.app

import io.bigmoeonedge.app.chat.FileAttachments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vocal MOE: the rules for files attached with the composer's "File" entry. */
class FileAttachmentsTest {
    @Test
    fun filesAreToldApartByTypeThenExtension() {
        assertTrue(FileAttachments.isPdf("application/pdf", "a.bin"))
        assertTrue(FileAttachments.isPdf("application/octet-stream", "Report.PDF"))
        assertFalse(FileAttachments.isPdf("text/plain", "a.txt"))
        assertTrue(FileAttachments.isText("text/plain", "a"))
        assertTrue(FileAttachments.isText("text/markdown", "a.md"))
        assertTrue(FileAttachments.isText("application/json", "a.json"))
        assertTrue(FileAttachments.isText("application/octet-stream", "notes.md"))
        assertTrue(FileAttachments.isText(null, "data.csv"))
        assertFalse(FileAttachments.isText("application/octet-stream", "photo.jpg"))
        assertFalse(FileAttachments.isText("image/png", "photo.png"))
    }

    @Test
    fun theBudgetLeavesRoomForTheReplyAndWhatIsHeld() {
        // 4096 tokens, nothing used: a quarter of 4096 is 1024, above the 512 reserve; 3072 tokens left, 3 chars each.
        assertEquals(3072 * 3, FileAttachments.charBudget(4096, 0))
        // Half used: 2048 left, reserve 512, 1536 tokens.
        assertEquals(1536 * 3, FileAttachments.charBudget(4096, 2048))
        // Unknown use assumes a quarter taken.
        assertEquals(FileAttachments.charBudget(4096, 1024), FileAttachments.charBudget(4096, -1))
        // Full context: nothing fits.
        assertEquals(0, FileAttachments.charBudget(4096, 4096))
        assertFalse(FileAttachments.fits(FileAttachments.charBudget(4096, 4000)))
        assertTrue(FileAttachments.fits(FileAttachments.charBudget(4096, 0)))
        // No model size known: a default.
        assertTrue(FileAttachments.charBudget(0, -1) > 0)
    }

    @Test
    fun shortTextIsNotCut() {
        val c = FileAttachments.truncate("hello world", 100)
        assertEquals("hello world", c.text)
        assertFalse(c.truncated)
    }

    @Test
    fun longTextIsCutAtAWordNearTheEnd() {
        val text = "one two three four five six seven eight nine ten"
        val c = FileAttachments.truncate(text, 20)
        assertTrue(c.truncated)
        assertTrue(c.text.length <= 20)
        assertEquals("one two three four", c.text)
    }

    @Test
    fun textWithoutBreaksIsCutAtTheBudgetAndNeverSplitsASurrogatePair() {
        val c = FileAttachments.truncate("x".repeat(50), 10)
        assertEquals(10, c.text.length)
        assertTrue(c.truncated)
        val emoji = "ab" + "\uD83D\uDE00" + "cd"
        val e = FileAttachments.truncate(emoji, 3)
        assertEquals("ab", e.text)
    }

    @Test
    fun emptyOrJunkPdfTextIsGarbageRealTextIsNot() {
        assertTrue(FileAttachments.isGarbage(""))
        assertTrue(FileAttachments.isGarbage("  \n "))
        assertTrue(FileAttachments.isGarbage("1"))
        assertTrue(FileAttachments.isGarbage("\uFFFD\uFFFD\uFFFD\uFFFD\uFFFD\uFFFD\uFFFD\uFFFD\uFFFD abc"))
        assertTrue(FileAttachments.isGarbage("\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\u000e\u000f\u0010"))
        assertFalse(FileAttachments.isGarbage("This is a normal paragraph of a PDF document, with punctuation."))
        assertFalse(FileAttachments.isGarbage("Invoice 2026-12-17: total 1,234.50 USD"))
    }

    @Test
    fun theFileGoesBeforeTheQuestionAsALabelledBlock() {
        val b = FileAttachments.block("notes.txt", "line one\nline two", false)
        assertEquals("[Attached file: notes.txt]\nline one\nline two\n[End of attached file]", b)
        val cut = FileAttachments.block("notes.txt", "line one", true)
        assertTrue(cut.contains(FileAttachments.TRUNCATED_NOTICE))
        assertEquals("$b\n\nSummarize it", FileAttachments.compose(listOf(b), "  Summarize it "))
        assertEquals(b, FileAttachments.compose(listOf(b), ""))
        assertEquals("hi", FileAttachments.compose(emptyList(), "hi"))
    }

    @Test
    fun decodingDropsAByteOrderMarkAndBinaryIsNoticed() {
        assertEquals("abc", FileAttachments.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "abc".toByteArray()))
        assertEquals("caf\u00e9", FileAttachments.decode("caf\u00e9".toByteArray()))
        assertTrue(FileAttachments.isBinary(byteArrayOf(1, 2, 0, 3)))
        assertFalse(FileAttachments.isBinary("plain text".toByteArray()))
    }
}
