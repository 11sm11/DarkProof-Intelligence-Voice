package io.bigmoeonedge.app.rag

import io.bigmoeonedge.app.engine.ChatMessage

/**
 * Splices top-k retrieved chunks with explicit citation markers into the prompt or chat messages
 * before the localhost request to bmoe-server.
 */
object RagPromptSplicer {
    const val DEFAULT_MAX_CONTEXT_CHARS = 6_000

    /** Formats retrieved chunks as a numbered context block carrying source + page/line citations. */
    fun formatContextBlock(
        hits: List<RetrievalHit>,
        maxContextChars: Int = DEFAULT_MAX_CONTEXT_CHARS,
    ): String {
        if (hits.isEmpty() || maxContextChars <= 0) return ""
        val sb = StringBuilder()
        sb.append("[Retrieved document excerpts — cite using [n] when answering]\n")
        for ((idx, hit) in hits.withIndex()) {
            val c = hit.citation
            val header = "[${idx + 1}] ${c.sourceFileName} (${c.locationLabel()})\n"
            val body = hit.chunk.text.trim()
            val entry = "$header$body\n\n"
            if (sb.length + entry.length > maxContextChars) {
                val remaining = maxContextChars - sb.length - header.length - 4
                if (remaining > 32) {
                    sb.append(header).append(body.take(remaining).trimEnd()).append("...\n\n")
                }
                break
            }
            sb.append(entry)
        }
        sb.append("[End retrieved document excerpts]")
        return sb.toString()
    }

    /**
     * Prepends retrieved context to a single user prompt before sending to bmoe-server.
     * Returns [userPrompt] unchanged when [hits] is empty.
     */
    fun splicePrompt(
        userPrompt: String,
        hits: List<RetrievalHit>,
        maxContextChars: Int = DEFAULT_MAX_CONTEXT_CHARS,
    ): String {
        if (hits.isEmpty()) return userPrompt
        val block = formatContextBlock(hits, maxContextChars)
        if (block.isEmpty()) return userPrompt
        return "$block\n\n$userPrompt"
    }

    /**
     * Splices retrieved context into the final user turn of an OpenAI-format message list
     * before [io.bigmoeonedge.app.engine.ChatProtocol.requestBody] sends it to /v1/chat/completions.
     */
    fun spliceMessages(
        messages: List<ChatMessage>,
        hits: List<RetrievalHit>,
        maxContextChars: Int = DEFAULT_MAX_CONTEXT_CHARS,
    ): List<ChatMessage> {
        if (hits.isEmpty() || messages.isEmpty()) return messages
        val lastUserIdx = messages.indexOfLast { it.role == "user" }
        if (lastUserIdx < 0) return messages
        val target = messages[lastUserIdx]
        val spliced = target.copy(content = splicePrompt(target.content, hits, maxContextChars))
        return messages.toMutableList().apply { this[lastUserIdx] = spliced }
    }
}
