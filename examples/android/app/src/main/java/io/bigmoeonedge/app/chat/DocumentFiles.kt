package io.bigmoeonedge.app.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Vocal MOE: a file picked with the composer's "File" entry, read into what goes with the next
 * message. Call off the main thread. A text file is read as UTF-8 and cut to [budget] characters.
 * A PDF has its text pulled out with PdfBox-Android; when that is empty or garbage (a scanned
 * PDF), its pages are drawn with Android's PdfRenderer and go as images, if the loaded model
 * reads images and [imageSlots] are free. Anything that cannot be read comes back as [Result.Error]
 * with a sentence for the person.
 */
object DocumentFiles {
    sealed class Result {
        /** Text going before the question, as the labelled block. */
        data class Text(val name: String, val block: String, val truncated: Boolean) : Result()

        /** A scanned PDF's pages, as data URLs, going with the images. */
        data class Pages(val name: String, val images: List<String>, val pagesTotal: Int) : Result()

        data class Error(val message: String) : Result()
    }

    fun read(ctx: Context, uri: Uri, budget: Int, vision: Boolean, imageSlots: Int, longSide: Int): Result {
        val name = displayName(ctx, uri)
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()
        return try {
            when {
                FileAttachments.isPdf(mime, name) -> readPdf(ctx, uri, name, budget, vision, imageSlots, longSide)
                FileAttachments.isText(mime, name) -> readText(ctx, uri, name, budget)
                else -> Result.Error("Can't read \"$name\": only text files and PDFs can be attached.")
            }
        } catch (e: IOException) {
            Result.Error("Can't read \"$name\": the file could not be opened.")
        } catch (e: SecurityException) {
            Result.Error("Can't read \"$name\": the file could not be opened.")
        } catch (e: OutOfMemoryError) {
            Result.Error("Can't read \"$name\": the file is too large.")
        }
    }

    private fun displayName(ctx: Context, uri: Uri): String {
        val fromProvider = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
            }
        }.getOrNull()
        return fromProvider ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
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

    private fun readText(ctx: Context, uri: Uri, name: String, budget: Int): Result {
        if (!FileAttachments.fits(budget)) return Result.Error("Can't attach \"$name\": the conversation nearly fills the model's context.")
        // At most 4 bytes a character in UTF-8, and one more to see whether there is more.
        val limit = budget.toLong() * 4 + 4
        val bytes = readBytes(ctx, uri, limit) ?: return Result.Error("Can't read \"$name\": the file could not be opened.")
        if (FileAttachments.isBinary(bytes)) return Result.Error("Can't read \"$name\": it is not a text file.")
        val more = bytes.size > limit
        val text = FileAttachments.decode(bytes)
        if (text.isBlank()) return Result.Error("Can't read \"$name\": the file is empty.")
        val cut = FileAttachments.truncate(text, budget)
        val truncated = cut.truncated || more
        return Result.Text(name, FileAttachments.block(name, cut.text, truncated), truncated)
    }

    private fun readPdf(ctx: Context, uri: Uri, name: String, budget: Int, vision: Boolean, imageSlots: Int, longSide: Int): Result {
        val bytes = readBytes(ctx, uri, FileAttachments.MAX_PDF_BYTES)
            ?: return Result.Error("Can't read \"$name\": the file could not be opened.")
        if (bytes.size > FileAttachments.MAX_PDF_BYTES) {
            return Result.Error("Can't read \"$name\": the PDF is larger than " + (FileAttachments.MAX_PDF_BYTES / (1024 * 1024)) + " MB.")
        }
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(ctx.applicationContext)

        var encrypted = false
        val extracted: String? = try {
            PDDocument.load(bytes).use { doc ->
                encrypted = doc.isEncrypted
                PDFTextStripper().getText(doc)
            }
        } catch (e: InvalidPasswordException) {
            return Result.Error("Can't read \"$name\": the PDF is password-protected.")
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            return Result.Error("Can't read \"$name\": the PDF is too large.")
        }
        if (extracted == null) {
            // PdfBox could not open it: tell a password-protected PDF from a damaged one.
            return Result.Error(
                if (encrypted || looksEncrypted(bytes)) "Can't read \"$name\": the PDF is password-protected."
                else "Can't read \"$name\": the PDF is damaged or not a PDF.",
            )
        }
        if (!FileAttachments.isGarbage(extracted)) {
            if (!FileAttachments.fits(budget)) return Result.Error("Can't attach \"$name\": the conversation nearly fills the model's context.")
            val cut = FileAttachments.truncate(extracted, budget)
            return Result.Text(name, FileAttachments.block(name, cut.text, cut.truncated), cut.truncated)
        }

        // No real text: a scanned PDF. Its pages go as images, only to a model that reads them.
        if (!vision) return Result.Error("Can't read that PDF: it's a scanned document and this model can't view images.")
        if (imageSlots <= 0) return Result.Error("Can't attach \"$name\": at most " + ImageAttachments.MAX_IMAGES + " images go in one message.")
        return renderPages(ctx, bytes, name, imageSlots, longSide)
    }

    /** Whether the file's trailer names an /Encrypt entry, as far as a scan of the bytes can tell. */
    private fun looksEncrypted(bytes: ByteArray): Boolean =
        String(bytes, Charsets.ISO_8859_1).contains("/Encrypt")

    private fun renderPages(ctx: Context, bytes: ByteArray, name: String, imageSlots: Int, longSide: Int): Result {
        val dir = File(ctx.cacheDir, "files").apply { mkdirs() }
        val tmp = File.createTempFile("attach-", ".pdf", dir)
        try {
            tmp.writeBytes(bytes)
            val fd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(fd)
            } catch (e: SecurityException) {
                fd.close()
                return Result.Error("Can't read \"$name\": the PDF is password-protected.")
            } catch (e: IOException) {
                fd.close()
                return Result.Error("Can't read \"$name\": the PDF is damaged or not a PDF.")
            }
            renderer.use { r ->
                val total = r.pageCount
                if (total == 0) return Result.Error("Can't read \"$name\": the PDF has no pages.")
                val side = if (longSide > 0) longSide else 1536
                val images = ArrayList<String>()
                for (i in 0 until minOf(total, imageSlots)) {
                    val page = r.openPage(i)
                    val scale = side.toFloat() / maxOf(page.width, page.height)
                    val w = (page.width * scale).toInt().coerceAtLeast(1)
                    val h = (page.height * scale).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    page.close()
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    bmp.recycle()
                    val jpeg = out.toByteArray()
                    if (ImageAttachments.accept("image/jpeg", jpeg.size.toLong(), images.size) == null) {
                        images.add(ImageAttachments.dataUrl("image/jpeg", jpeg))
                    }
                }
                if (images.isEmpty()) return Result.Error("Can't read \"$name\": its pages could not be turned into images.")
                return Result.Pages(name, images, total)
            }
        } finally {
            tmp.delete()
        }
    }
}
