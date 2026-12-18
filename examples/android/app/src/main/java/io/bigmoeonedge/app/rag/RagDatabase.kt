package io.bigmoeonedge.app.rag

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Android SQLite store for RAG documents, overlapping text chunks, deep-link citation metadata,
 * and int8 scalar-quantized 384-dim embeddings (~388 bytes/vector; ~38.8 MB at 100k chunks).
 */
class RagDatabase(
    context: Context,
    dbName: String = DB_NAME,
) : SQLiteOpenHelper(context.applicationContext, dbName, null, DB_VERSION) {

    companion object {
        const val DB_NAME = "vocal_moe_rag.db"
        const val DB_VERSION = 1

        private const val TABLE_DOCUMENTS = "rag_documents"
        private const val TABLE_CHUNKS = "rag_chunks"
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_DOCUMENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source_file_name TEXT NOT NULL,
                source_uri TEXT NOT NULL UNIQUE,
                source_type TEXT NOT NULL,
                chunk_count INTEGER NOT NULL DEFAULT 0,
                indexed_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_CHUNKS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                document_id INTEGER NOT NULL REFERENCES $TABLE_DOCUMENTS(id) ON DELETE CASCADE,
                chunk_index INTEGER NOT NULL,
                page_number INTEGER,
                start_line INTEGER,
                end_line INTEGER,
                text TEXT NOT NULL,
                embedding_int8 BLOB NOT NULL,
                embedding_scale REAL NOT NULL,
                embedding_dim INTEGER NOT NULL DEFAULT $EMBEDDING_DIM
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_rag_chunks_doc ON $TABLE_CHUNKS(document_id)")
        db.execSQL("CREATE INDEX idx_rag_docs_uri ON $TABLE_DOCUMENTS(source_uri)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Initial v1 schema.
    }

    /**
     * Atomically replaces any prior version of [sourceUri] and inserts all chunks with their
     * quantized int8 embeddings. Returns the saved document and the assigned (chunkId, vector) pairs.
     */
    fun upsertDocumentWithChunks(
        sourceFileName: String,
        sourceUri: String,
        sourceType: SourceType,
        chunksWithVectors: List<Pair<DocumentChunk, QuantizedVector>>,
        indexedAtMs: Long = System.currentTimeMillis(),
    ): Pair<IndexedDocument, List<Pair<Long, QuantizedVector>>> {
        val db = writableDatabase
        val inserted = ArrayList<Pair<Long, QuantizedVector>>(chunksWithVectors.size)
        var docId = -1L

        db.beginTransaction()
        try {
            db.delete(TABLE_DOCUMENTS, "source_uri = ?", arrayOf(sourceUri))

            val docValues = ContentValues().apply {
                put("source_file_name", sourceFileName)
                put("source_uri", sourceUri)
                put("source_type", sourceType.name)
                put("chunk_count", chunksWithVectors.size)
                put("indexed_at_ms", indexedAtMs)
            }
            docId = db.insertOrThrow(TABLE_DOCUMENTS, null, docValues)

            for ((chunk, vec) in chunksWithVectors) {
                val cv = ContentValues().apply {
                    put("document_id", docId)
                    put("chunk_index", chunk.chunkIndex)
                    if (chunk.pageNumber != null) put("page_number", chunk.pageNumber) else putNull("page_number")
                    if (chunk.startLine != null) put("start_line", chunk.startLine) else putNull("start_line")
                    if (chunk.endLine != null) put("end_line", chunk.endLine) else putNull("end_line")
                    put("text", chunk.text)
                    put("embedding_int8", vec.bytes)
                    put("embedding_scale", vec.scale)
                    put("embedding_dim", vec.dimensions)
                }
                val chunkId = db.insertOrThrow(TABLE_CHUNKS, null, cv)
                inserted += chunkId to vec
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        val doc = IndexedDocument(
            id = docId,
            sourceFileName = sourceFileName,
            sourceUri = sourceUri,
            sourceType = sourceType,
            chunkCount = inserted.size,
            indexedAtMs = indexedAtMs,
        )
        return doc to inserted
    }

    /** Deletes a document and cascades to all of its chunks; returns the removed chunk IDs. */
    fun deleteDocument(documentId: Long): List<Long> {
        val db = writableDatabase
        val removedIds = ArrayList<Long>()
        db.beginTransaction()
        try {
            db.rawQuery("SELECT id FROM $TABLE_CHUNKS WHERE document_id = ?", arrayOf(documentId.toString())).use { c ->
                while (c.moveToNext()) removedIds += c.getLong(0)
            }
            db.delete(TABLE_DOCUMENTS, "id = ?", arrayOf(documentId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return removedIds
    }

    fun listDocuments(): List<IndexedDocument> {
        val out = ArrayList<IndexedDocument>()
        readableDatabase.rawQuery(
            "SELECT id, source_file_name, source_uri, source_type, chunk_count, indexed_at_ms FROM $TABLE_DOCUMENTS ORDER BY indexed_at_ms DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val type = runCatching { SourceType.valueOf(c.getString(3)) }.getOrDefault(SourceType.TEXT)
                out += IndexedDocument(
                    id = c.getLong(0),
                    sourceFileName = c.getString(1),
                    sourceUri = c.getString(2),
                    sourceType = type,
                    chunkCount = c.getInt(4),
                    indexedAtMs = c.getLong(5),
                )
            }
        }
        return out
    }

    fun chunkCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_CHUNKS", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    /** Streams all stored int8 vectors for hydrating [QuantizedVectorIndex] on startup. */
    fun loadAllVectors(): List<Pair<Long, QuantizedVector>> {
        val out = ArrayList<Pair<Long, QuantizedVector>>()
        readableDatabase.rawQuery(
            "SELECT id, embedding_int8, embedding_scale FROM $TABLE_CHUNKS",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val bytes = c.getBlob(1) ?: continue
                val scale = c.getFloat(2)
                out += id to QuantizedVector(bytes, scale)
            }
        }
        return out
    }

    /** Fetches full chunk text + deep-link citation metadata for the requested chunk IDs. */
    fun getChunksByIds(ids: List<Long>): Map<Long, DocumentChunk> {
        if (ids.isEmpty()) return emptyMap()
        val placeholders = ids.joinToString(",") { "?" }
        val args = ids.map { it.toString() }.toTypedArray()
        val sql = """
            SELECT c.id, c.document_id, d.source_file_name, d.source_uri, d.source_type,
                   c.page_number, c.start_line, c.end_line, c.chunk_index, c.text
            FROM $TABLE_CHUNKS c
            INNER JOIN $TABLE_DOCUMENTS d ON d.id = c.document_id
            WHERE c.id IN ($placeholders)
        """.trimIndent()

        val map = HashMap<Long, DocumentChunk>(ids.size)
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val type = runCatching { SourceType.valueOf(c.getString(4)) }.getOrDefault(SourceType.TEXT)
                map[id] = DocumentChunk(
                    id = id,
                    documentId = c.getLong(1),
                    sourceFileName = c.getString(2),
                    sourceUri = c.getString(3),
                    sourceType = type,
                    pageNumber = if (c.isNull(5)) null else c.getInt(5),
                    startLine = if (c.isNull(6)) null else c.getInt(6),
                    endLine = if (c.isNull(7)) null else c.getInt(7),
                    chunkIndex = c.getInt(8),
                    text = c.getString(9),
                )
            }
        }
        return map
    }
}
