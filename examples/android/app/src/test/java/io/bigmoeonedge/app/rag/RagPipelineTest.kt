package io.bigmoeonedge.app.rag

import io.bigmoeonedge.app.engine.ChatMessage
import io.bigmoeonedge.app.engine.SseEvent
import io.bigmoeonedge.app.engine.SseParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RagPipelineTest {

    /** Deterministic bag-of-keywords 384-dim embedder for pure-JVM pipeline tests. */
    private class StubEmbedder : TextEmbedder {
        override val dimensions: Int = EMBEDDING_DIM
        override fun isReady(): Boolean = true
        override fun embed(text: String): FloatArray {
            val v = FloatArray(EMBEDDING_DIM)
            val words = text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            for (w in words) {
                val bucket = (w.hashCode() and 0x7fffffff) % EMBEDDING_DIM
                v[bucket] += 1f
            }
            return EmbeddingMath.l2Normalize(v)
        }
    }

    @Test
    fun wordPieceTokenizerProducesClsBodyAndSep() {
        val tok = WordPieceTokenizer.fromVocabLines(
            listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "hello", "world", "play", "##ing", "."),
            maxLength = 16,
        )
        val out = tok.tokenize("Hello playing.")
        // [CLS]=2, hello=4, play=6, ##ing=7, .=8, [SEP]=3
        assertEquals(listOf(2L, 4L, 6L, 7L, 8L, 3L), out.inputIds.toList())
        assertEquals(List(6) { 1L }, out.attentionMask.toList())
    }

    @Test
    fun promptSplicerInjectsCitationsIntoPromptAndChatMessages() {
        val chunk = DocumentChunk(
            id = 11L,
            documentId = 3L,
            sourceFileName = "handbook.pdf",
            sourceUri = "content://docs/handbook.pdf",
            sourceType = SourceType.PDF,
            pageNumber = 7,
            chunkIndex = 2,
            text = "Reset the device by holding the power key for five seconds.",
        )
        val hits = listOf(RetrievalHit(chunk, 0.91f))

        val splicedPrompt = RagPromptSplicer.splicePrompt("How do I reset the device?", hits)
        assertTrue(splicedPrompt.contains("[1] handbook.pdf (p. 7)"))
        assertTrue(splicedPrompt.contains("holding the power key"))
        assertTrue(splicedPrompt.endsWith("How do I reset the device?"))

        val messages = listOf(
            ChatMessage("system", "Be concise."),
            ChatMessage("user", "How do I reset the device?"),
        )
        val splicedMessages = RagPromptSplicer.spliceMessages(messages, hits)
        assertEquals(2, splicedMessages.size)
        assertEquals("Be concise.", splicedMessages[0].content)
        assertTrue(splicedMessages[1].content.contains("[1] handbook.pdf (p. 7)"))
    }

    @Test
    fun retrieverEmitsSearchingAndFoundSseStatusEventsOverSseParser() {
        val embedder = StubEmbedder()
        val index = QuantizedVectorIndex(dimensions = EMBEDDING_DIM)

        val pdfChunk = DocumentChunk(
            id = 1L,
            documentId = 10L,
            sourceFileName = "manual.pdf",
            sourceUri = "content://docs/manual.pdf",
            sourceType = SourceType.PDF,
            pageNumber = 4,
            chunkIndex = 0,
            text = "Battery replacement procedure requires removing four Torx screws.",
        )
        val txtChunk = DocumentChunk(
            id = 2L,
            documentId = 11L,
            sourceFileName = "changelog.txt",
            sourceUri = "content://docs/changelog.txt",
            sourceType = SourceType.TEXT,
            startLine = 15,
            endLine = 22,
            chunkIndex = 0,
            text = "Added voice mode toggle and updated theme colors.",
        )

        index.addFloat(pdfChunk.id, embedder.embed(pdfChunk.text))
        index.addFloat(txtChunk.id, embedder.embed(txtChunk.text))

        val store = mapOf(pdfChunk.id to pdfChunk, txtChunk.id to txtChunk)
        val retriever = RagRetriever(
            embedder = embedder,
            index = index,
            indexedFileNames = { listOf("manual.pdf", "changelog.txt") },
            fetchChunks = { ids -> ids.mapNotNull { id -> store[id]?.let { id to it } }.toMap() },
        )

        val emittedWire = StringBuilder()
        val outcome = retriever.retrieve(
            query = "How do I replace the battery with Torx screws?",
            conversationId = "conv-42",
            topK = 2,
            minScore = 0.10f,
            emitEvent = { ev: SseEvent -> emittedWire.append(RagEvents.formatSseWire(ev)) },
        )

        // Parse the emitted SSE wire stream through the app's existing SseParser.
        val parser = SseParser()
        val events = parser.push(emittedWire.toString()) + parser.end()
        assertEquals(2, events.size)

        // 1) Before retrieval: "searching your documents" naming the source files.
        assertEquals(RagEvents.EVENT_RAG_STATUS, events[0].event)
        val searchingJson = JSONObject(events[0].data)
        val searchingStatus = RagEvents.parseStatus(searchingJson)!!
        assertEquals(RagStatus.Stage.SEARCHING, searchingStatus.stage)
        assertTrue(searchingStatus.message.contains("searching your documents"))
        assertTrue(searchingStatus.message.contains("manual.pdf"))
        assertTrue(searchingStatus.message.contains("changelog.txt"))

        // 2) After retrieval: "found N relevant sections" naming the hit file(s) + citations.
        assertEquals(RagEvents.EVENT_RAG_STATUS, events[1].event)
        val foundJson = JSONObject(events[1].data)
        val foundStatus = RagEvents.parseStatus(foundJson)!!
        assertEquals(RagStatus.Stage.FOUND, foundStatus.stage)
        assertTrue(foundStatus.message.contains("found 1 relevant section"))
        assertTrue(foundStatus.message.contains("manual.pdf"))

        val citations = RagEvents.parseCitations(foundJson)
        assertEquals(1, citations.size)
        assertEquals("manual.pdf", citations[0].sourceFileName)
        assertEquals(4, citations[0].pageNumber)
        assertEquals("content://docs/manual.pdf#page=4", citations[0].deepLinkUri())

        // 3) Prompt was spliced with the retrieved chunk and citation marker.
        assertTrue(outcome.splicedPrompt.contains("[1] manual.pdf (p. 4)"))
        assertTrue(outcome.splicedPrompt.contains("four Torx screws"))
    }
}
