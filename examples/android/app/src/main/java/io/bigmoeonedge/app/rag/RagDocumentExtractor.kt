package io.bigmoeonedge.app.rag

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import io.bigmoeonedge.app.chat.FileAttachments
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Extracts and chunks PDF (page-by-page via PdfBox-Android) and plain text files (line-by-line)
 * for on-device RAG indexing. Rejects .doc/.docx and other unsupported formats.
 */
object RagDocumentExtractor {
    private const val MAX_TEXT_BYTES = 16L * 1024 * 1024

    sealed class Result {
        data class Success(
            val fileName: String,
            val uri: String,
            val sourceType: SourceType,
            val chunks: List<DocumentChunk>,
        ) : Result()

        data class Error(val message: String) : Result()
    }

    fun extract(
        ctx: Context,
        uri: Uri,
        chunkSize: Int = RagChunker.DEFAULT_CHUNK_SIZE,
        overlap: Int = RagChunker.DEFAULT_OVERLAP,
        displayName: String? = null,
        mimeType: String? = null,
    ): Result {
        val name = displayName?.takeIf { it.isNotBlank() } ?: displayName(ctx, uri)
        val mime = mimeType ?: runCatching { ctx.contentResolver.getType(uri) }.getOrNull()
        val sourceType = RagChunker.classifySource(mime, name)
            ?: return Result.Error("Can't index \"$name\": only PDF and plain text files are supported.")

        return try {
            when (sourceType) {
                SourceType.PDF -> extractPdf(ctx, uri, name, chunkSize, overlap)
                SourceType.TEXT -> extractPlainText(ctx, uri, name, chunkSize, overlap)
            }
        } catch (_: IOException) {
            Result.Error("Can't index \"$name\": the file could not be opened.")
        } catch (_: SecurityException) {
            Result.Error("Can't index \"$name\": the file could not be opened.")
        } catch (_: OutOfMemoryError) {
            Result.Error("Can't index \"$name\": the file is too large.")
        }
    }

    private fun extractPdf(
        ctx: Context,
        uri: Uri,
        name: String,
        chunkSize: Int,
        overlap: Int,
    ): Result {
        val bytes = readBytes(ctx, uri, FileAttachments.MAX_PDF_BYTES)
            ?: return Result.Error("Can't index \"$name\": the file could not be opened.")
        if (bytes.size > FileAttachments.MAX_PDF_BYTES) {
            return Result.Error("Can't index \"$name\": the PDF exceeds the size limit.")
        }
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(ctx.applicationContext)

        val pages = ArrayList<Pair<Int, String>>()
        try {
            PDDocument.load(bytes).use { doc ->
                val stripper = PDFTextStripper()
                val totalPages = doc.numberOfPages
                for (page in 1..totalPages) {
                    stripper.startPage = page
                    stripper.endPage = page
                    val pageText = stripper.getText(doc).orEmpty()
                    if (pageText.isNotBlank() && !FileAttachments.isGarbage(pageText)) {
                        pages += page to pageText
                    }
                }
            }
        } catch (_: InvalidPasswordException) {
            return Result.Error("Can't index \"$name\": the PDF is password-protected.")
        } catch (_: Exception) {
            return Result.Error("Can't index \"$name\": the PDF could not be read.")
        }

        if (pages.isEmpty()) {
            return Result.Error("Can't index \"$name\": no extractable text was found in this PDF.")
        }
        val chunks = RagChunker.chunkPdfPages(pages, name, uri.toString(), chunkSize, overlap)
        return Result.Success(name, uri.toString(), SourceType.PDF, chunks)
    }

    private fun extractPlainText(
        ctx: Context,
        uri: Uri,
        name: String,
        chunkSize: Int,
        overlap: Int,
    ): Result {
        val bytes = readBytes(ctx, uri, MAX_TEXT_BYTES)
            ?: return Result.Error("Can't index \"$name\": the file could not be opened.")
        if (FileAttachments.isBinary(bytes)) {
            return Result.Error("Can't index \"$name\": it is not a plain text file.")
        }
        val text = FileAttachments.decode(bytes)
        if (text.isBlank()) {
            return Result.Error("Can't index \"$name\": the file is empty.")
        }
        val chunks = RagChunker.chunkPlainText(text, name, uri.toString(), chunkSize, overlap)
        return Result.Success(name, uri.toString(), SourceType.TEXT, chunks)
    }

    private fun displayName(ctx: Context, uri: Uri): String {
        val fromProvider = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
            }
        }.getOrNull()
        return fromProvider ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document"
    }

    private fun readBytes(ctx: Context, uri: Uri, limit: Long): ByteArray? =
        ctx.contentResolver.openInputStream(uri)?.use { readUpTo(it, limit + 1) }

    private fun readUpTo(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var left = limit
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
        return out.toByteArray()
    }
}
