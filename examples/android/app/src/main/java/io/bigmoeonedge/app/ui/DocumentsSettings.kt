package io.bigmoeonedge.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.bigmoeonedge.app.rag.RagEngine
import io.bigmoeonedge.app.rag.RagModelStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DOCUMENT_PICKER_TYPES = arrayOf("application/pdf", "text/*")

/**
 * Vocal MOE: Settings > Documents, the on-device RAG store. Imports the 384-dim embedding model
 * (model.onnx) and its vocab.txt into filesDir/rag/model/, indexes picked PDFs and plain text files,
 * and lists the indexed documents with a Remove action each.
 */
@Composable
fun DocumentsSection(open: Boolean, onToggle: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rag by RagEngine.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { RagEngine.refresh(ctx) }

    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { RagEngine.importModelFile(ctx, uri) }
    }
    val pickVocab = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { RagEngine.importVocabFile(ctx, uri) }
    }
    val pickDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val (name, mime) = withContext(Dispatchers.IO) {
                val n = runCatching {
                    ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                    }
                }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document"
                n to runCatching { ctx.contentResolver.getType(uri) }.getOrNull()
            }
            RagEngine.ingestFromUri(ctx, uri, name, mime)
        }
    }

    val status = RagModelStatus.describe(rag)
    BmoeCard(padding = 12.dp) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Documents", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (rag.ready) "Ready" else "Model not installed",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.width(8.dp))
                Text(if (open) "v" else ">", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Hint("PDFs and text files indexed on this phone, searched when you ask a question.")
        }
        if (!open) return@BmoeCard

        Text(
            "Embedding model: $status",
            fontSize = 13.sp,
            color = if (rag.ready) MaterialTheme.colorScheme.onSurface else warnColor(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(shape = Corner, onClick = { pickModel.launch(arrayOf("*/*")) }, enabled = !rag.indexing, modifier = Modifier.weight(1f)) {
                Text("Import model (.onnx)")
            }
            OutlinedButton(shape = Corner, onClick = { pickVocab.launch(arrayOf("*/*")) }, enabled = !rag.indexing, modifier = Modifier.weight(1f)) {
                Text("Import vocab (.txt)")
            }
        }
        OutlinedButton(shape = Corner, onClick = { pickDocument.launch(DOCUMENT_PICKER_TYPES) }, enabled = !rag.indexing, modifier = Modifier.fillMaxWidth()) {
            Text(if (rag.indexing) "Indexing…" else "Add document")
        }

        if (rag.documents.isEmpty()) {
            Hint("No documents indexed yet.")
        } else {
            rag.documents.forEach { doc ->
                key(doc.id) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(doc.sourceFileName, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${doc.chunkCount} " + if (doc.chunkCount == 1) "section" else "sections",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(shape = Corner, enabled = !rag.indexing, onClick = { scope.launch { RagEngine.removeDocument(doc.id.toString()) } }) {
                            Text("Remove")
                        }
                    }
                }
            }
        }

        rag.error?.let { Text(it, fontSize = 12.sp, color = warnColor()) }
        if (rag.error == null) rag.statusMessage?.let { Hint(it) }
    }
}
