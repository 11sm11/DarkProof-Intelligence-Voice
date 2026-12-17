package io.bigmoeonedge.app.chat

/**
 * Vocal MOE: files attached with the composer's "File" entry (text files and PDFs). The rules that
 * need no Android: which files are taken, how much text fits the model's context, whether text read
 * from a PDF is real text or nothing (a scanned PDF), and the labelled block the text goes into.
 * Pure, so they are tested on the JVM; [DocumentFiles] does the reading.
 */
object FileAttachments {
    /** The types the system file picker offers: text files, the text-like application types, and PDFs. */
    val PICKER_TYPES = arrayOf(
        "text/*",
        "application/json",
        "application/xml",
        "application/x-yaml",
        "application/yaml",
        "application/javascript",
        "application/pdf",
    )

    private val TEXT_EXTENSIONS = setOf(
        "txt", "text", "md", "markdown", "csv", "tsv", "json", "xml", "yaml", "yml", "log", "ini", "cfg",
        "conf", "toml", "html", "htm", "css", "js", "kt", "java", "py", "c", "h", "cpp", "sh", "sql", "rst",
    )

    private val TEXT_APPLICATION_TYPES = setOf(
        "application/json", "application/xml", "application/x-yaml", "application/yaml",
        "application/javascript", "application/x-javascript", "application/toml", "application/csv",
    )

    /** Characters per token, the low end of the usual 3 to 4, so the estimate stays under the real count. */
    const val CHARS_PER_TOKEN = 3

    /** Tokens left for the reply, and for what the conversation already holds when that is not known. */
    private const val REPLY_RESERVE = 512

    /** The smallest budget worth attaching: below it the file would be cut to almost nothing. */
    private const val MIN_CHARS = 200

    /** The largest PDF read; text extraction holds the whole file in memory. */
    const val MAX_PDF_BYTES = 50L * 1024 * 1024

    const val TRUNCATED_NOTICE = "[The file was cut here to fit the model's context.]"

    fun isPdf(mime: String?, name: String): Boolean =
        mime == "application/pdf" || name.substringAfterLast('.', "").equals("pdf", ignoreCase = true)

    /** Whether a picked file is read as text: by its type, or, when the provider names none useful, by its extension. */
    fun isText(mime: String?, name: String): Boolean {
        val m = mime?.lowercase()?.substringBefore(';')?.trim()
        if (m != null && (m.startsWith("text/") || m in TEXT_APPLICATION_TYPES)) return true
        if (m == null || m == "application/octet-stream" || m == "application/binary") {
            return name.substringAfterLast('.', "").lowercase() in TEXT_EXTENSIONS
        }
        return false
    }

    /**
     * How many characters of a file may go with the next message. [nCtx] is the model's context in
     * tokens; [usedTokens] what the conversation holds already (the last answer's n_past), or -1
     * when it is not known, in which case a quarter of the context is assumed taken. A quarter of
     * what is left, at least [REPLY_RESERVE] tokens, stays for the reply and the question.
     */
    fun charBudget(nCtx: Int, usedTokens: Int): Int {
        if (nCtx <= 0) return 4000 * CHARS_PER_TOKEN
        val used = if (usedTokens >= 0) usedTokens.coerceAtMost(nCtx) else nCtx / 4
        val remaining = (nCtx - used).coerceAtLeast(0)
        val reserve = maxOf(REPLY_RESERVE, remaining / 4)
        return (remaining - reserve).coerceAtLeast(0) * CHARS_PER_TOKEN
    }

    /** Whether [budget] leaves room for a file at all. */
    fun fits(budget: Int): Boolean = budget >= MIN_CHARS

    data class Cut(val text: String, val truncated: Boolean)

    /** [text] cut to [budget] characters, at a line break or space when one is near the end. */
    fun truncate(text: String, budget: Int): Cut {
        if (text.length <= budget) return Cut(text, false)
        var end = budget.coerceAtLeast(0)
        // Never split a surrogate pair.
        if (end > 0 && end < text.length && text[end - 1].isHighSurrogate()) end--
        val window = text.substring(0, end)
        val brk = maxOf(window.lastIndexOf('\n'), window.lastIndexOf(' '))
        val cut = if (brk > end * 0.8) window.substring(0, brk) else window
        return Cut(cut.trimEnd(), true)
    }

    /**
     * Whether [text] read from a PDF is no real text: empty, or mostly characters that are not
     * letters, digits or ordinary punctuation (a scanned PDF, or one whose fonts carry no mapping).
     */
    fun isGarbage(text: String): Boolean {
        var visible = 0
        var good = 0
        var replacement = 0
        for (c in text) {
            if (c.isWhitespace()) continue
            visible++
            if (c == '\uFFFD') replacement++
            if (c.isLetterOrDigit() || c in ".,;:!?'\"()-/\\@#$%&*+=_[]{}<>|~^") good++
        }
        if (visible < 8) return true
        if (replacement * 20 > visible) return true
        return good * 100 < visible * 60
    }

    /** The file's text as it goes into the message, before the question. */
    fun block(name: String, text: String, truncated: Boolean): String = buildString {
        append("[Attached file: ").append(name).append("]\n")
        append(text.trim())
        if (truncated) append('\n').append(TRUNCATED_NOTICE)
        append("\n[End of attached file]")
    }

    /** The message sent: the file's block (or blocks), then the question. */
    fun compose(blocks: List<String>, question: String): String {
        val q = question.trim()
        if (blocks.isEmpty()) return q
        return blocks.joinToString("\n\n") + if (q.isEmpty()) "" else "\n\n$q"
    }

    /** The text of a file, from its bytes: UTF-8, a leading byte order mark dropped. */
    fun decode(bytes: ByteArray): String {
        val s = bytes.toString(Charsets.UTF_8)
        return if (s.startsWith('\uFEFF')) s.substring(1) else s
    }

    /** Whether the bytes are not text at all: a NUL byte in the first part of the file. */
    fun isBinary(bytes: ByteArray): Boolean {
        val n = minOf(bytes.size, 8000)
        for (i in 0 until n) if (bytes[i].toInt() == 0) return true
        return false
    }
}
