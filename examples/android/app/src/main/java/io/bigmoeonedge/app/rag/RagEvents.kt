package io.bigmoeonedge.app.rag

import io.bigmoeonedge.app.engine.SseEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * SSE status events emitted over the existing event stream before and after RAG retrieval:
 *  - Before retrieval: "searching your documents" naming the source file(s).
 *  - After retrieval: "found N relevant sections" naming the file(s) hit, plus citations.
 */
object RagEvents {
    const val EVENT_RAG_STATUS = "rag_status"

    /** Builds the pre-retrieval SSE status event naming the source file(s) being searched. */
    fun searchingEvent(conversationId: String?, sourceFiles: List<String>): SseEvent {
        val uniqueFiles = sourceFiles.filter { it.isNotBlank() }.distinct()
        val fileList = uniqueFiles.joinToString(", ")
        val message = if (fileList.isNotEmpty()) {
            "searching your documents ($fileList)"
        } else {
            "searching your documents"
        }
        val payload = JSONObject()
            .put("stage", "searching")
            .put("message", message)
            .put("files", JSONArray(uniqueFiles))
        if (!conversationId.isNullOrEmpty()) payload.put("conversation", conversationId)
        return SseEvent(EVENT_RAG_STATUS, payload.toString())
    }

    /** Builds the post-retrieval SSE status event naming the hit file(s) and attaching citations. */
    fun foundEvent(conversationId: String?, hits: List<RetrievalHit>): SseEvent {
        val count = hits.size
        val hitFiles = hits.map { it.citation.sourceFileName }.filter { it.isNotBlank() }.distinct()
        val sectionWord = if (count == 1) "section" else "sections"
        val fileSuffix = if (hitFiles.isNotEmpty()) " (${hitFiles.joinToString(", ")})" else ""
        val message = "found $count relevant $sectionWord$fileSuffix"
        val payload = JSONObject()
            .put("stage", "found")
            .put("count", count)
            .put("message", message)
            .put("files", JSONArray(hitFiles))
            .put("citations", ChunkCitation.listToJson(hits.map { it.citation }))
        if (!conversationId.isNullOrEmpty()) payload.put("conversation", conversationId)
        return SseEvent(EVENT_RAG_STATUS, payload.toString())
    }

    /** Serializes an [SseEvent] to standard text/event-stream wire format compatible with SseParser. */
    fun formatSseWire(event: SseEvent): String = "event: ${event.event}\ndata: ${event.data}\n\n"

    /** Parses a [RagStatus] from a [EVENT_RAG_STATUS] JSON payload. */
    fun parseStatus(data: JSONObject): RagStatus? {
        val stage = when (data.optString("stage")) {
            "searching" -> RagStatus.Stage.SEARCHING
            "found" -> RagStatus.Stage.FOUND
            else -> return null
        }
        val msg = data.optString("message")
        if (msg.isEmpty()) return null
        val filesArr = data.optJSONArray("files")
        val files = if (filesArr != null) {
            (0 until filesArr.length()).mapNotNull { i -> filesArr.optString(i).takeIf { it.isNotEmpty() } }
        } else {
            emptyList()
        }
        return RagStatus(
            stage = stage,
            message = msg,
            files = files,
            hitCount = data.optInt("count", 0),
        )
    }

    /** Extracts the citation list carried by a "found" [EVENT_RAG_STATUS] payload. */
    fun parseCitations(data: JSONObject): List<ChunkCitation> =
        ChunkCitation.listFromJson(data.optJSONArray("citations"))
}
