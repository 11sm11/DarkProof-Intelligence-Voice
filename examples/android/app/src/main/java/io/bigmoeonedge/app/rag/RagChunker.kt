package io.bigmoeonedge.app.rag

import io.bigmoeonedge.app.chat.FileAttachments

/**
 * Pure-Kotlin overlapping-window chunker for PDF pages and plain text files.
 *
 * Ingests PDF and plain text ONLY: .doc, .docx, and other binary formats are rejected.
 * PDF chunks carry their 1-based [DocumentChunk.pageNumber]; plain text chunks carry
 * 1-based [DocumentChunk.startLine] and [DocumentChunk.endLine].
 */
object RagChunker {
    const val DEFAULT_CHUNK_SIZE = 500
    const val DEFAULT_OVERLAP = 100

    private val REJECTED_EXTENSIONS = setOf("doc", "docx", "rtf", "odt", "xls", "xlsx", "ppt", "pptx")

    /**
     * Returns [SourceType.PDF] or [SourceType.TEXT] if the file is supported for RAG ingestion,
     * or null if unsupported (including .doc/.docx).
     */
    fun classifySource(mime: String?, fileName: String): SourceType? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val m = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (ext in REJECTED_EXTENSIONS) return null
        if (m == "application/msword" || m.contains("wordprocessingml")) return null
        return when {
            FileAttachments.isPdf(mime, fileName) -> SourceType.PDF
            FileAttachments.isText(mime, fileName) -> SourceType.TEXT
            else -> null
        }
    }

    /**
     * Chunks PDF text extracted page-by-page (1-based page numbers) into overlapping windows.
     */
    fun chunkPdfPages(
        pages: List<Pair<Int, String>>,
        sourceFileName: String,
        sourceUri: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_OVERLAP,
    ): List<DocumentChunk> {
        validateWindow(chunkSize, overlap)
        val out = ArrayList<DocumentChunk>()
        var chunkIndex = 0
        for ((pageNumber, rawPage) in pages) {
            require(pageNumber >= 1) { "PDF pageNumber must be 1-based, got $pageNumber" }
            val normalized = rawPage.replace("\r\n", "\n").replace('\r', '\n').trim()
            if (normalized.isEmpty()) continue
            val windows = splitOverlapping(normalized, chunkSize, overlap)
            for (window in windows) {
                out += DocumentChunk(
                    sourceFileName = sourceFileName,
                    sourceUri = sourceUri,
                    sourceType = SourceType.PDF,
                    pageNumber = pageNumber,
                    startLine = null,
                    endLine = null,
                    chunkIndex = chunkIndex++,
                    text = window,
                )
            }
        }
        return out
    }

    /**
     * Chunks plain text line-by-line into overlapping windows, preserving 1-based [startLine]
     * and [endLine] metadata for every chunk.
     */
    fun chunkPlainText(
        text: String,
        sourceFileName: String,
        sourceUri: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_OVERLAP,
    ): List<DocumentChunk> {
        validateWindow(chunkSize, overlap)
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        if (normalized.isBlank()) return emptyList()

        val lines = normalized.split('\n')
        val out = ArrayList<DocumentChunk>()
        var chunkIndex = 0
        var lineIdx = 0

        while (lineIdx < lines.size) {
            while (lineIdx < lines.size && lines[lineIdx].isBlank()) lineIdx++
            if (lineIdx >= lines.size) break

            val firstLine = lines[lineIdx]
            if (firstLine.length > chunkSize) {
                val lineNumber = lineIdx + 1
                for (sub in splitOverlapping(firstLine.trim(), chunkSize, overlap)) {
                    out += DocumentChunk(
                        sourceFileName = sourceFileName,
                        sourceUri = sourceUri,
                        sourceType = SourceType.TEXT,
                        pageNumber = null,
                        startLine = lineNumber,
                        endLine = lineNumber,
                        chunkIndex = chunkIndex++,
                        text = sub,
                    )
                }
                lineIdx++
                continue
            }

            val startLineIdx = lineIdx
            val sb = StringBuilder()
            var endLineIdx = lineIdx

            while (lineIdx < lines.size) {
                val candidate = lines[lineIdx]
                val extra = if (sb.isEmpty()) candidate.length else candidate.length + 1
                if (sb.isNotEmpty() && sb.length + extra > chunkSize) break
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(candidate)
                endLineIdx = lineIdx
                lineIdx++
            }

            val chunkText = sb.toString().trim()
            if (chunkText.isNotEmpty()) {
                out += DocumentChunk(
                    sourceFileName = sourceFileName,
                    sourceUri = sourceUri,
                    sourceType = SourceType.TEXT,
                    pageNumber = null,
                    startLine = startLineIdx + 1,
                    endLine = endLineIdx + 1,
                    chunkIndex = chunkIndex++,
                    text = chunkText,
                )
            }

            if (lineIdx >= lines.size) break

            if (overlap > 0 && endLineIdx > startLineIdx) {
                var backChars = 0
                var rewindTo = endLineIdx + 1
                var i = endLineIdx
                while (i > startLineIdx && backChars < overlap) {
                    backChars += lines[i].length + 1
                    rewindTo = i
                    i--
                }
                lineIdx = rewindTo.coerceAtLeast(startLineIdx + 1)
            }
        }
        return out
    }

    private fun validateWindow(chunkSize: Int, overlap: Int) {
        require(chunkSize > 0) { "chunkSize must be > 0" }
        require(overlap in 0 until chunkSize) { "overlap ($overlap) must be in 0..<$chunkSize" }
    }

    private fun splitOverlapping(text: String, chunkSize: Int, overlap: Int): List<String> {
        if (text.length <= chunkSize) return listOf(text)
        val result = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            val hardEnd = minOf(start + chunkSize, text.length)
            var end = hardEnd
            if (hardEnd < text.length) {
                val minBreak = start + (chunkSize * 2) / 3
                var probe = hardEnd
                while (probe > minBreak && !text[probe - 1].isWhitespace()) probe--
                if (probe > minBreak) end = probe
            }
            val piece = text.substring(start, end).trim()
            if (piece.isNotEmpty()) result += piece
            if (end >= text.length) break
            val nextStart = (end - overlap).coerceAtLeast(start + 1)
            start = nextStart
            while (start < text.length && text[start].isWhitespace()) start++
        }
        return result
    }
}
