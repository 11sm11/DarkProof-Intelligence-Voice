package io.bigmoeonedge.app.rag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RagChunkerTest {

    @Test
    fun classifySourceAcceptsPdfAndPlainTextOnly() {
        assertEquals(SourceType.PDF, RagChunker.classifySource("application/pdf", "manual.pdf"))
        assertEquals(SourceType.TEXT, RagChunker.classifySource("text/plain", "notes.txt"))
        assertEquals(SourceType.TEXT, RagChunker.classifySource("text/markdown", "readme.md"))
        // Explicitly reject .doc, .docx, and other office/binary formats.
        assertNull(RagChunker.classifySource("application/msword", "legacy.doc"))
        assertNull(RagChunker.classifySource("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "report.docx"))
        assertNull(RagChunker.classifySource(null, "draft.doc"))
        assertNull(RagChunker.classifySource(null, "draft.docx"))
        assertNull(RagChunker.classifySource("image/png", "photo.png"))
    }

    @Test
    fun chunkPdfPagesPreservesOneBasedPageNumbersAndOverlap() {
        val page1 = (1..20).joinToString(" ") { "alpha$it" } // ~160 chars
        val page2 = (1..25).joinToString(" ") { "beta$it" }  // ~180 chars
        val chunks = RagChunker.chunkPdfPages(
            pages = listOf(1 to page1, 2 to page2),
            sourceFileName = "guide.pdf",
            sourceUri = "content://docs/guide.pdf",
            chunkSize = 80,
            overlap = 20,
        )

        assertTrue("Expected multiple overlapping chunks", chunks.size >= 4)
        val p1Chunks = chunks.filter { it.pageNumber == 1 }
        val p2Chunks = chunks.filter { it.pageNumber == 2 }
        assertTrue(p1Chunks.size >= 2)
        assertTrue(p2Chunks.size >= 2)

        // Verify metadata and deep-link citation for PDF chunks.
        for ((idx, chunk) in chunks.withIndex()) {
            assertEquals(SourceType.PDF, chunk.sourceType)
            assertEquals("guide.pdf", chunk.sourceFileName)
            assertEquals("content://docs/guide.pdf", chunk.sourceUri)
            assertNotNull(chunk.pageNumber)
            assertNull(chunk.startLine)
            assertNull(chunk.endLine)
            assertEquals(idx, chunk.chunkIndex)
        }
        assertEquals("content://docs/guide.pdf#page=2", p2Chunks.first().toCitation().deepLinkUri())

        // Verify overlap between consecutive windows on page 1.
        val tailWords = p1Chunks[0].text.split(" ").takeLast(2)
        assertTrue(
            "Expected overlap token in second chunk: tail=$tailWords, second=${p1Chunks[1].text}",
            tailWords.any { p1Chunks[1].text.contains(it) },
        )
    }

    @Test
    fun chunkPlainTextPreservesOneBasedLineRangesAndOverlap() {
        val lines = (1..12).map { i -> "Line $i: on-device retrieval keeps local documents private." }
        val text = lines.joinToString("\n")
        val chunks = RagChunker.chunkPlainText(
            text = text,
            sourceFileName = "notes.txt",
            sourceUri = "content://docs/notes.txt",
            chunkSize = 180,
            overlap = 60,
        )

        assertTrue("Expected multiple overlapping text chunks", chunks.size >= 3)
        assertEquals(1, chunks.first().startLine)
        assertEquals(12, chunks.last().endLine)

        for (chunk in chunks) {
            assertEquals(SourceType.TEXT, chunk.sourceType)
            assertNull(chunk.pageNumber)
            assertNotNull(chunk.startLine)
            assertNotNull(chunk.endLine)
            assertTrue(chunk.startLine!! <= chunk.endLine!!)
        }

        // Consecutive chunks should overlap in line numbers.
        assertTrue(
            "Expected line overlap between chunk 0 and chunk 1",
            chunks[1].startLine!! <= chunks[0].endLine!!,
        )
        val firstCite = chunks[0].toCitation()
        assertEquals("content://docs/notes.txt#L${firstCite.startLine}-${firstCite.endLine}", firstCite.deepLinkUri())
    }
}
