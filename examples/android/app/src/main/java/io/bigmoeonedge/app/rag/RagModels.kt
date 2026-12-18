package io.bigmoeonedge.app.rag

import org.json.JSONArray
import org.json.JSONObject

/** Fixed embedding dimensionality for 384-dim quantized MiniLM/BGE sentence encoders. */
const val EMBEDDING_DIM = 384

/** Target maximum index capacity for on-device int8 vector storage (~38 MB at 384 dims). */
const val MAX_INDEX_CHUNKS = 100_000

/** Supported RAG ingestion formats: PDF and plain text only (no .doc/.docx). */
enum class SourceType {
    PDF,
    TEXT,
}

/** One document ingested into the local SQLite RAG store. */
data class IndexedDocument(
    val id: Long,
    val sourceFileName: String,
    val sourceUri: String,
    val sourceType: SourceType,
    val chunkCount: Int,
    val indexedAtMs: Long,
)

/**
 * Citation metadata stored per chunk so the UI can deep-link to the exact PDF page
 * or plain text line range.
 */
data class ChunkCitation(
    val documentId: Long,
    val chunkId: Long,
    val sourceFileName: String,
    val sourceUri: String,
    val sourceType: SourceType,
    /** 1-based page number for PDF chunks; null for plain text chunks. */
    val pageNumber: Int? = null,
    /** 1-based start line for plain text chunks; null for PDF chunks. */
    val startLine: Int? = null,
    /** 1-based end line (inclusive) for plain text chunks; null for PDF chunks. */
    val endLine: Int? = null,
    val chunkIndex: Int = 0,
) {
    /** Human-readable locator shown in prompt context and UI citations. */
    fun locationLabel(): String = when (sourceType) {
        SourceType.PDF -> if (pageNumber != null) "p. $pageNumber" else "chunk ${chunkIndex + 1}"
        SourceType.TEXT -> when {
            startLine != null && endLine != null && startLine == endLine -> "L$startLine"
            startLine != null && endLine != null -> "L$startLine-$endLine"
            startLine != null -> "L$startLine"
            else -> "chunk ${chunkIndex + 1}"
        }
    }

    /** Deep-link URI fragment pointing to the PDF page or text line range. */
    fun deepLinkUri(): String = when (sourceType) {
        SourceType.PDF -> if (pageNumber != null) "$sourceUri#page=$pageNumber" else sourceUri
        SourceType.TEXT -> when {
            startLine != null && endLine != null -> "$sourceUri#L$startLine-$endLine"
            startLine != null -> "$sourceUri#L$startLine"
            else -> sourceUri
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("document_id", documentId)
        .put("chunk_id", chunkId)
        .put("source_file_name", sourceFileName)
        .put("source_uri", sourceUri)
        .put("source_type", sourceType.name)
        .put("chunk_index", chunkIndex)
        .put("deep_link_uri", deepLinkUri())
        .put("location_label", locationLabel())
        .apply {
            if (pageNumber != null) put("page_number", pageNumber)
            if (startLine != null) put("start_line", startLine)
            if (endLine != null) put("end_line", endLine)
        }

    companion object {
        fun fromJson(o: JSONObject): ChunkCitation = ChunkCitation(
            documentId = o.optLong("document_id", 0L),
            chunkId = o.optLong("chunk_id", 0L),
            sourceFileName = o.optString("source_file_name"),
            sourceUri = o.optString("source_uri"),
            sourceType = runCatching { SourceType.valueOf(o.optString("source_type")) }.getOrDefault(SourceType.TEXT),
            pageNumber = if (o.has("page_number") && !o.isNull("page_number")) o.optInt("page_number") else null,
            startLine = if (o.has("start_line") && !o.isNull("start_line")) o.optInt("start_line") else null,
            endLine = if (o.has("end_line") && !o.isNull("end_line")) o.optInt("end_line") else null,
            chunkIndex = o.optInt("chunk_index", 0),
        )

        fun listToJson(citations: List<ChunkCitation>): JSONArray =
            JSONArray().apply { citations.forEach { put(it.toJson()) } }

        fun listFromJson(arr: JSONArray?): List<ChunkCitation> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let(::fromJson)
            }
        }
    }
}

/** One overlapping text window extracted from a PDF page or plain text file. */
data class DocumentChunk(
    val id: Long = 0L,
    val documentId: Long = 0L,
    val sourceFileName: String,
    val sourceUri: String,
    val sourceType: SourceType,
    val pageNumber: Int? = null,
    val startLine: Int? = null,
    val endLine: Int? = null,
    val chunkIndex: Int,
    val text: String,
) {
    fun toCitation(): ChunkCitation = ChunkCitation(
        documentId = documentId,
        chunkId = id,
        sourceFileName = sourceFileName,
        sourceUri = sourceUri,
        sourceType = sourceType,
        pageNumber = pageNumber,
        startLine = startLine,
        endLine = endLine,
        chunkIndex = chunkIndex,
    )
}

/** A retrieved chunk paired with its similarity score and deep-link citation. */
data class RetrievalHit(
    val chunk: DocumentChunk,
    val score: Float,
    val citation: ChunkCitation = chunk.toCitation(),
)

/** Live RAG retrieval status carried over the SSE stream to the chat UI. */
data class RagStatus(
    val stage: Stage,
    val message: String,
    val files: List<String> = emptyList(),
    val hitCount: Int = 0,
) {
    enum class Stage {
        SEARCHING,
        FOUND,
    }
}
