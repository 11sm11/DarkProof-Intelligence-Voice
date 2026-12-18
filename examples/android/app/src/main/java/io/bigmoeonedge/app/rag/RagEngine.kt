package io.bigmoeonedge.app.rag

import android.content.Context
import android.net.Uri
import io.bigmoeonedge.app.engine.SseEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Result of one RAG retrieval pass: top-k hits, deep-link citations, and spliced prompt. */
data class RetrievalOutcome(
    val hits: List<RetrievalHit>,
    val citations: List<ChunkCitation>,
    val splicedPrompt: String,
)

/**
 * Pure-Kotlin retrieval coordinator: emits SSE status events before and after search, runs
 * nearest-neighbor lookup on [QuantizedVectorIndex], and splices top-k chunks into the prompt.
 */
class RagRetriever(
    private val embedder: TextEmbedder,
    private val index: QuantizedVectorIndex,
    private val indexedFileNames: () -> List<String>,
    private val fetchChunks: (List<Long>) -> Map<Long, DocumentChunk>,
) {
    fun retrieve(
        query: String,
        conversationId: String?,
        topK: Int = DEFAULT_TOP_K,
        minScore: Float = DEFAULT_MIN_SCORE,
        maxContextChars: Int = RagPromptSplicer.DEFAULT_MAX_CONTEXT_CHARS,
        emitEvent: (SseEvent) -> Unit = {},
    ): RetrievalOutcome {
        if (!embedder.isReady() || index.size() == 0 || query.isBlank()) {
            return RetrievalOutcome(emptyList(), emptyList(), query)
        }

        val sourceFiles = indexedFileNames()
        emitEvent(RagEvents.searchingEvent(conversationId, sourceFiles))

        val queryVec = embedder.embed(query)
        val scored = index.search(queryVec, topK, minScore)
        val chunkMap = fetchChunks(scored.map { it.chunkId })
        val hits = scored.mapNotNull { s ->
            val chunk = chunkMap[s.chunkId] ?: return@mapNotNull null
            RetrievalHit(chunk = chunk, score = s.score, citation = chunk.toCitation())
        }

        emitEvent(RagEvents.foundEvent(conversationId, hits))
        val spliced = RagPromptSplicer.splicePrompt(query, hits, maxContextChars)
        return RetrievalOutcome(
            hits = hits,
            citations = hits.map { it.citation },
            splicedPrompt = spliced,
        )
    }

    companion object {
        const val DEFAULT_TOP_K = 5
        const val DEFAULT_MIN_SCORE = 0.20f
    }
}

/** What Settings > Documents shows: the embedding model's files, the indexed documents, and progress. */
data class RagUiState(
    val modelPresent: Boolean = false,
    val vocabPresent: Boolean = false,
    val ready: Boolean = false,
    val documents: List<IndexedDocument> = emptyList(),
    val totalChunks: Int = 0,
    val indexing: Boolean = false,
    val statusMessage: String? = null,
    val error: String? = null,
)

/** Pure rules for the Documents section's model status line; tested on the JVM. */
object RagModelStatus {
    /** "Ready", or which of model.onnx and vocab.txt is still missing, or that they could not be loaded. */
    fun describe(s: RagUiState): String = when {
        s.ready -> "Ready"
        !s.modelPresent && !s.vocabPresent -> "Not installed: import model.onnx and vocab.txt."
        !s.modelPresent -> "Not installed: import model.onnx."
        !s.vocabPresent -> "Not installed: import vocab.txt."
        else -> "model.onnx and vocab.txt are there but could not be loaded."
    }
}

/**
 * App-wide on-device RAG engine combining [RagDatabase], [QuantizedVectorIndex],
 * [OnnxTextEmbedder], and [RagDocumentExtractor].
 */
object RagEngine {
    sealed class IngestResult {
        data class Indexed(val document: IndexedDocument) : IngestResult()
        data class Error(val message: String) : IngestResult()
    }

    private val lock = Any()
    @Volatile private var db: RagDatabase? = null
    @Volatile private var embedder: OnnxTextEmbedder? = null
    @Volatile private var hydrated = false
    private val index = QuantizedVectorIndex(dimensions = EMBEDDING_DIM, maxCapacity = MAX_INDEX_CHUNKS)
    private val work = Mutex()
    private val _state = MutableStateFlow(RagUiState())

    /** The Documents section's view of the model files, the indexed documents, and indexing progress. */
    val state: StateFlow<RagUiState> = _state.asStateFlow()

    /** Expected on-device folder for model.onnx and vocab.txt. */
    fun modelDir(ctx: Context): File = File(ctx.applicationContext.filesDir, "rag/model")

    fun init(ctx: Context) {
        val appCtx = ctx.applicationContext
        synchronized(lock) {
            if (db == null) db = RagDatabase(appCtx)
            if (embedder == null) embedder = OnnxTextEmbedder(modelDir(appCtx))
        }
    }

    fun isReady(): Boolean = embedder?.isReady() == true

    fun hasIndexedDocuments(): Boolean {
        val database = db ?: return false
        ensureHydrated(database)
        return index.size() > 0
    }

    fun listDocuments(): List<IndexedDocument> = db?.listDocuments().orEmpty()

    /**
     * Ingests a PDF or plain text file into SQLite and updates the in-memory quantized index.
     * Call off the main thread.
     */
    fun ingest(
        ctx: Context,
        uri: Uri,
        chunkSize: Int = RagChunker.DEFAULT_CHUNK_SIZE,
        overlap: Int = RagChunker.DEFAULT_OVERLAP,
    ): IngestResult {
        init(ctx)
        val database = db ?: return IngestResult.Error("RAG database is not initialized.")
        val emb = embedder ?: return IngestResult.Error("RAG embedder is not initialized.")
        if (!emb.isReady()) {
            return IngestResult.Error(
                "Embedding model not installed. Place ${OnnxTextEmbedder.MODEL_FILE_NAME} and " +
                    "${OnnxTextEmbedder.VOCAB_FILE_NAME} in ${emb.modelDir.absolutePath}.",
            )
        }
        ensureHydrated(database)

        val extracted = RagDocumentExtractor.extract(ctx, uri, chunkSize, overlap)
        if (extracted is RagDocumentExtractor.Result.Error) return IngestResult.Error(extracted.message)
        val ok = extracted as RagDocumentExtractor.Result.Success
        if (ok.chunks.isEmpty()) return IngestResult.Error("No text chunks were extracted from \"${ok.fileName}\".")

        val pairs = ArrayList<Pair<DocumentChunk, QuantizedVector>>(ok.chunks.size)
        for (chunk in ok.chunks) {
            val vec = QuantizedVector.quantize(emb.embed(chunk.text))
            pairs += chunk to vec
        }

        val (doc, inserted) = database.upsertDocumentWithChunks(
            sourceFileName = ok.fileName,
            sourceUri = ok.uri,
            sourceType = ok.sourceType,
            chunksWithVectors = pairs,
        )
        // Reload index to cleanly replace any previous chunks for the same URI.
        index.loadAll(database.loadAllVectors())
        return IngestResult.Indexed(doc)
    }

    fun deleteDocument(documentId: Long) {
        val database = db ?: return
        val removed = database.deleteDocument(documentId)
        for (chunkId in removed) index.remove(chunkId)
    }

    // ── Settings > Documents ──

    /** Re-reads the model files, whether they load, and the indexed documents into [state]. */
    suspend fun refresh(ctx: Context) = withContext(Dispatchers.IO) {
        init(ctx)
        refreshState()
    }

    /**
     * Copies a picked .onnx file into modelDir/model.onnx, reloads the embedder, and updates [state].
     * Runs off the main thread. Returns null on success, or a sentence for the person.
     */
    suspend fun importModelFile(ctx: Context, uri: Uri): String? =
        importFile(ctx, uri, OnnxTextEmbedder.MODEL_FILE_NAME)

    /**
     * Copies a picked vocab.txt into modelDir/vocab.txt, reloads the embedder, and updates [state].
     * Runs off the main thread. Returns null on success, or a sentence for the person.
     */
    suspend fun importVocabFile(ctx: Context, uri: Uri): String? =
        importFile(ctx, uri, OnnxTextEmbedder.VOCAB_FILE_NAME)

    private suspend fun importFile(ctx: Context, uri: Uri, fileName: String): String? = withContext(Dispatchers.IO) {
        work.withLock {
            init(ctx)
            val dir = modelDir(ctx).apply { mkdirs() }
            val target = File(dir, fileName)
            val tmp = File(dir, "$fileName.part")
            val problem: String? = try {
                val input = ctx.contentResolver.openInputStream(uri)
                    ?: throw IOException("the file could not be opened")
                input.use { src -> FileOutputStream(tmp).use { out -> src.copyTo(out) } }
                if (tmp.length() == 0L) throw IOException("the file is empty")
                if (target.exists() && !target.delete()) throw IOException("the old $fileName could not be replaced")
                if (!tmp.renameTo(target)) throw IOException("$fileName could not be saved")
                embedder?.reload()
                null
            } catch (e: Exception) {
                "Can't import $fileName: ${e.message ?: "the file could not be read"}."
            } catch (e: OutOfMemoryError) {
                "Can't import $fileName: the file is too large."
            } finally {
                if (tmp.exists()) tmp.delete()
            }
            refreshState(
                status = if (problem == null) "Imported $fileName." else null,
                error = problem,
            )
            problem
        }
    }

    /**
     * Indexes a picked PDF or plain text file for RAG: extract, chunk, embed, store in SQLite and
     * the index. Runs off the main thread and reports progress, result and errors through [state].
     */
    suspend fun ingestFromUri(ctx: Context, uri: Uri, displayName: String, mimeType: String?): IngestResult =
        withContext(Dispatchers.IO) {
            work.withLock {
                init(ctx)
                val name = displayName.ifBlank { "document" }
                _state.update { it.copy(indexing = true, statusMessage = "Indexing \"$name\"…", error = null) }
                val result = try {
                    ingestChecked(ctx, uri, name, mimeType)
                } catch (e: Exception) {
                    IngestResult.Error("Can't index \"$name\": ${e.message ?: "the file could not be read"}.")
                } catch (e: OutOfMemoryError) {
                    IngestResult.Error("Can't index \"$name\": the file is too large.")
                }
                when (result) {
                    is IngestResult.Indexed -> refreshState(
                        status = "Indexed \"${result.document.sourceFileName}\" (${result.document.chunkCount} " +
                            (if (result.document.chunkCount == 1) "section)." else "sections)."),
                        error = null,
                        indexing = false,
                    )
                    is IngestResult.Error -> refreshState(status = null, error = result.message, indexing = false)
                }
                result
            }
        }

    private fun ingestChecked(ctx: Context, uri: Uri, name: String, mimeType: String?): IngestResult {
        val database = db ?: return IngestResult.Error("RAG database is not initialized.")
        val emb = embedder ?: return IngestResult.Error("RAG embedder is not initialized.")
        if (RagChunker.classifySource(mimeType ?: runCatching { ctx.contentResolver.getType(uri) }.getOrNull(), name) == null) {
            return IngestResult.Error("Can't index \"$name\": only PDF and plain text files are supported.")
        }
        if (!emb.isReady()) return IngestResult.Error(missingModelMessage(emb))
        ensureHydrated(database)

        val extracted = RagDocumentExtractor.extract(ctx, uri, displayName = name, mimeType = mimeType)
        if (extracted is RagDocumentExtractor.Result.Error) return IngestResult.Error(extracted.message)
        val ok = extracted as RagDocumentExtractor.Result.Success
        if (ok.chunks.isEmpty()) return IngestResult.Error("No text chunks were extracted from \"${ok.fileName}\".")

        val pairs = ArrayList<Pair<DocumentChunk, QuantizedVector>>(ok.chunks.size)
        for (chunk in ok.chunks) {
            pairs += chunk to QuantizedVector.quantize(emb.embed(chunk.text))
        }
        val (doc, _) = database.upsertDocumentWithChunks(
            sourceFileName = ok.fileName,
            sourceUri = ok.uri,
            sourceType = ok.sourceType,
            chunksWithVectors = pairs,
        )
        index.loadAll(database.loadAllVectors())
        return IngestResult.Indexed(doc)
    }

    private fun missingModelMessage(emb: OnnxTextEmbedder): String {
        val missing = listOfNotNull(
            OnnxTextEmbedder.MODEL_FILE_NAME.takeIf { !emb.modelFile.isFile },
            OnnxTextEmbedder.VOCAB_FILE_NAME.takeIf { !emb.vocabFile.isFile },
        )
        return if (missing.isEmpty()) "Can't index: the embedding model could not be loaded."
        else "Can't index: import ${missing.joinToString(" and ")} first."
    }

    /** Removes an indexed document from SQLite and its vectors from the index. Runs off the main thread. */
    suspend fun removeDocument(documentId: String) = withContext(Dispatchers.IO) {
        work.withLock {
            val id = documentId.toLongOrNull() ?: return@withLock
            val database = db ?: return@withLock
            ensureHydrated(database)
            val name = database.listDocuments().firstOrNull { it.id == id }?.sourceFileName
            deleteDocument(id)
            refreshState(status = name?.let { "Removed \"$it\"." }, error = null)
        }
    }

    private fun refreshState(status: String? = _state.value.statusMessage, error: String? = _state.value.error, indexing: Boolean = _state.value.indexing) {
        val database = db
        val emb = embedder
        val docs = database?.listDocuments().orEmpty()
        _state.value = RagUiState(
            modelPresent = emb?.modelFile?.isFile == true,
            vocabPresent = emb?.vocabFile?.isFile == true,
            ready = emb?.isReady() == true,
            documents = docs,
            totalChunks = database?.chunkCount() ?: 0,
            indexing = indexing,
            statusMessage = status,
            error = error,
        )
    }

    /**
     * Runs retrieval for [query], emits pre/post SSE status events via [emitEvent], and returns
     * the spliced prompt + citation metadata for the upcoming bmoe-server call.
     */
    fun retrieveAndEmit(
        query: String,
        conversationId: String?,
        topK: Int = RagRetriever.DEFAULT_TOP_K,
        emitEvent: (SseEvent) -> Unit,
    ): RetrievalOutcome {
        val database = db ?: return RetrievalOutcome(emptyList(), emptyList(), query)
        val emb = embedder ?: return RetrievalOutcome(emptyList(), emptyList(), query)
        if (!emb.isReady()) return RetrievalOutcome(emptyList(), emptyList(), query)
        ensureHydrated(database)
        if (index.size() == 0) return RetrievalOutcome(emptyList(), emptyList(), query)

        val retriever = RagRetriever(
            embedder = emb,
            index = index,
            indexedFileNames = { database.listDocuments().map { it.sourceFileName } },
            fetchChunks = { ids -> database.getChunksByIds(ids) },
        )
        return retriever.retrieve(
            query = query,
            conversationId = conversationId,
            topK = topK,
            emitEvent = emitEvent,
        )
    }

    private fun ensureHydrated(database: RagDatabase) {
        if (hydrated) return
        synchronized(lock) {
            if (hydrated) return
            index.loadAll(database.loadAllVectors())
            hydrated = true
        }
    }
}
