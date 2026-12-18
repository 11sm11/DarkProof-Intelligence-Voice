package io.bigmoeonedge.app.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.bigmoeonedge.app.R
import io.bigmoeonedge.app.chat.Chat
import io.bigmoeonedge.app.chat.ConversationSummary
import io.bigmoeonedge.app.chat.DocumentFiles
import io.bigmoeonedge.app.chat.FileAttachments
import io.bigmoeonedge.app.chat.ImageAttachments
import io.bigmoeonedge.app.chat.ImageDetailPrefs
import io.bigmoeonedge.app.chat.ImageShrink
import io.bigmoeonedge.app.chat.ItemReducer
import io.bigmoeonedge.app.chat.ConversationStatus
import io.bigmoeonedge.app.chat.Prefill
import io.bigmoeonedge.app.rag.RagStatus
import io.bigmoeonedge.app.text.Words
import io.bigmoeonedge.app.engine.ApiException
import io.bigmoeonedge.app.engine.Decide
import io.bigmoeonedge.app.engine.Decisions
import io.bigmoeonedge.app.engine.Engine
import io.bigmoeonedge.app.engine.contextWarning
import io.bigmoeonedge.app.engine.planFigures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
// DarkProof voice: the microphone and the voice switch in the composer.
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import io.bigmoeonedge.app.voice.Voice
// DarkProof voice: call mode.
import io.bigmoeonedge.app.voice.Call
import androidx.compose.ui.platform.LocalView

/** Where the chat's error cards and an answer's figures lead: the other screens. */
data class ChatNav(
    val openModels: () -> Unit,
    val openSetting: (String) -> Unit,
    val openPlan: () -> Unit = {},
    val openMetrics: () -> Unit = {},
)

/**
 * The chat: the conversations (the server's, docs/agent.md; plain chat on a phone) in a drawer;
 * the open one in the middle as its messages; the composer at the bottom where a thumb reaches it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(modifier: Modifier = Modifier, nav: ChatNav) {
    val chat by Chat.state.collectAsStateWithLifecycle()
    val engine by Engine.state.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf<ConversationSummary?>(null) }
    var renaming by remember { mutableStateOf<ConversationSummary?>(null) }
    var showSystem by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    val exitContext = LocalContext.current
    LaunchedEffect(Unit) { Chat.refreshConversations() }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            // The drawer is the shell: ink, its words on-shell, the open conversation's row lit.
            ModalDrawerSheet(drawerContainerColor = tokens.shell, drawerContentColor = tokens.onShell) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) { BrandMark() }
                    FilledTonalButton(
                        onClick = { Chat.newConversation(); scope.launch { drawer.close() } }, shape = Corner,
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = tokens.shellHi, contentColor = tokens.onShell),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(Words.t("conversation.new"))
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = tokens.shellHi)
                Text(
                    Words.t("conversation.list"), style = MaterialTheme.typography.titleSmall, color = tokens.onShellMuted,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
                )
                val stamp = remember { SimpleDateFormat("d MMM HH:mm", Locale.getDefault()) }
                // A filter on the titles, as the web sidebar's search: only what is listed, nothing fetched.
                var query by rememberSaveable { mutableStateOf("") }
                val listed = remember(chat.conversations, query) {
                    val q = query.trim()
                    if (q.isEmpty()) chat.conversations else chat.conversations.filter { it.title.contains(q, ignoreCase = true) }
                }
                if (chat.conversations.isNotEmpty()) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        placeholder = { Text(Words.t("conversation.search")) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, contentDescription = Words.t("action.close")) } },
                        shape = Corner,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = tokens.onShell, unfocusedTextColor = tokens.onShell,
                            focusedBorderColor = tokens.onShellMuted, unfocusedBorderColor = tokens.shellHi,
                            focusedPlaceholderColor = tokens.onShellMuted, unfocusedPlaceholderColor = tokens.onShellMuted,
                            focusedLeadingIconColor = tokens.onShellMuted, unfocusedLeadingIconColor = tokens.onShellMuted,
                            focusedTrailingIconColor = tokens.onShellMuted, unfocusedTrailingIconColor = tokens.onShellMuted,
                            cursorColor = tokens.onShell,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (chat.conversations.isNotEmpty() && listed.isEmpty()) {
                    Text(
                        Words.t("conversation.noMatch"), style = MaterialTheme.typography.bodySmall, color = tokens.onShellMuted,
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
                    )
                }
                if (chat.conversations.isEmpty()) {
                    Text(
                        Words.t("conversation.none"),
                        style = MaterialTheme.typography.bodySmall, color = tokens.onShellMuted,
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
                    )
                }
                val rowColours = NavigationDrawerItemDefaults.colors(
                    selectedContainerColor = tokens.shellHi,
                    unselectedContainerColor = Color.Transparent,
                    selectedTextColor = tokens.onShell,
                    unselectedTextColor = tokens.onShell,
                    selectedBadgeColor = tokens.onShellMuted,
                    unselectedBadgeColor = tokens.onShellMuted,
                )
                LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                    items(listed, key = { it.id }) { c ->
                        var menu by remember { mutableStateOf(false) }
                        NavigationDrawerItem(
                            colors = rowColours,
                            selected = c.id == chat.open?.id,
                            onClick = { Chat.open(c.id); scope.launch { drawer.close() } },
                            label = {
                                Column {
                                    Text(c.title.ifEmpty { Words.t("conversation.untitled") }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val meta = c.updated.takeIf { it > 0 }?.let { stamp.format(Date(it)) }.orEmpty()
                                        Text(meta, fontSize = 11.sp, color = tokens.onShellMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                        ConversationStateChip(c.state)
                                    }
                                }
                            },
                            badge = {
                                Box {
                                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More", tint = tokens.onShellMuted) }
                                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                        DropdownMenuItem(text = { Text(Words.t("conversation.rename")) }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; renaming = c })
                                        DropdownMenuItem(text = { Text(Words.t("action.delete")) }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; confirmDelete = c })
                                    }
                                }
                            },
                        )
                    }
                }
            }
        },
    ) {
        Column(modifier.fillMaxSize()) {
            TopAppBar(
                // The open conversation's title (the drawer is closed on a phone), and while it is
                // answered the model writing it, in small words under it (#803). No status words: the
                // status line over the bottom bar says what the engine does (one rule with the web UI).
                title = { ChatTitle(chat.open?.title, if (chat.running || chat.sending) engine.info?.model?.label else null) },
                navigationIcon = {
                    IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Filled.Menu, contentDescription = Words.t("conversation.list")) }
                },
                actions = {
                    IconButton(onClick = { showSystem = true }) { Icon(Icons.Filled.Info, contentDescription = Words.t("system.show")) }
                    if (chat.open != null) {
                        IconButton(onClick = { Chat.newConversation() }) { Icon(Icons.Filled.Add, contentDescription = Words.t("conversation.new")) }
                    }
                    IconButton(onClick = { confirmExit = true }) {
                        Icon(painterResource(R.drawable.ic_power), contentDescription = "Exit")
                    }
                },
                colors = shellTopBarColors(),
            )
            Transcript(Modifier.weight(1f), nav)
            Composer()
        }
    }

    confirmDelete?.let { c ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this conversation?") },
            text = { Text("\"${c.title.ifEmpty { "New chat" }}\" and everything in it is removed from the engine.") },
            confirmButton = { TextButton(onClick = { Chat.delete(c.id); confirmDelete = null }) { Text(Words.t("action.delete"), color = tokens.err) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(Words.t("action.cancel")) } },
        )
    }
    if (showSystem) SystemPromptDialog(chat.open?.id, chat.system) { showSystem = false }
    if (confirmExit) ExitConfirmDialog(onDismiss = { confirmExit = false }, onExit = { confirmExit = false; exitApp(exitContext) })
    renaming?.let { c ->
        var title by remember(c.id) { mutableStateOf(c.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(Words.t("conversation.rename")) },
            text = { OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { Chat.rename(c.id, title.trim()); renaming = null }, enabled = title.isNotBlank()) { Text(Words.t("action.save")) } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(Words.t("action.cancel")) } },
        )
    }
}

/**
 * The system prompt of conversation [id] (#625), or of the new chat when [id] is null: the person's
 * own, written here, and what the model reads before the conversation, exactly as the next message
 * sends it. Without a folder the person's text is all the model gets, as in llama.cpp's web UI.
 */
@Composable
private fun SystemPromptDialog(id: String?, current: String, onDismiss: () -> Unit) {
    var prompt by remember(id) { mutableStateOf<io.bigmoeonedge.app.engine.SystemPrompt?>(null) }
    var own by remember(id) { mutableStateOf(current) }
    var error by remember(id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(id, reload) {
        if (id == null) return@LaunchedEffect
        Engine.systemPrompt(id).onSuccess {
            prompt = it
            own = it.own
        }.onFailure { error = failed(Words.t("system.failed"), it) }
    }
    val p = prompt
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Words.t("system.title")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (p?.external == true) {
                    Text(Words.t("system.external"), fontSize = 13.sp)
                } else {
                    Text(
                        Words.t("system.lead"),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = own,
                        onValueChange = { own = it },
                        enabled = !saving,
                        placeholder = { Text(Words.t("system.placeholder")) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 10,
                    )
                    if (error.isNotEmpty()) Text(error, fontSize = 13.sp, color = warnColor())
                    if (p != null && p.added.isNotEmpty()) {
                        Text("What the model reads, with the folder's agent lines first:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(p.added, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    p?.tokens?.let {
                        Text("$it token${if (it == 1) "" else "s"} of the context", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            if (p?.external != true) {
                TextButton(enabled = own != current && !saving, onClick = {
                    saving = true
                    error = ""
                    Chat.setSystem(own) { ok ->
                        saving = false
                        when {
                            !ok -> error = "${Words.t("system.failed")} ${Chat.state.value.error.orEmpty()}"
                            id == null -> onDismiss()
                            else -> reload++
                        }
                    }
                }) { Text("Save") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(Words.t("action.close")) } },
    )
}

@Composable
fun ConversationStateChip(state: String) {
    when (state) {
        ConversationSummary.STATE_RUNNING -> Chip("running", tokens.accentInk)
        ConversationSummary.STATE_ERROR -> Chip("error", tokens.err)
    }
}

@Composable
private fun Transcript(modifier: Modifier, nav: ChatNav) {
    val chat by Chat.state.collectAsStateWithLifecycle()
    val decision by Decisions.state.collectAsStateWithLifecycle()
    // Only the context advice, not every token event: the transcript is the heaviest thing on screen.
    val ctxAdvice by remember { Engine.state.map { contextWarning(it.info?.model, it.params) }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    // The rate the plan predicts for the loaded model, read against each answer's own.
    val expectedTokS by remember {
        Engine.state.map { s -> s.plan?.takeIf { it.available && it.error.isEmpty() }?.let { planFigures(it).predictedTokS } }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(null)
    // DarkProof: a model many times the phone's memory is read from storage for every word.
    val heavy by remember {
        Engine.state.map { s -> s.info?.let { i -> i.model?.path?.let { it to i.ramTotalMib } } }.distinctUntilChanged()
            .map { it?.let { (path, ram) -> LargeModel.of(path, ram) } }
    }.collectAsStateWithLifecycle(null)
    val listState = rememberLazyListState()
    val shown = chat.items
    val againOn = remember(shown) { ItemReducer.answerAgainOn(shown) }
    val working = chat.running && shown.lastOrNull()?.streaming != true
    val total = shown.size + (if (working || chat.sending) 1 else 0) + (if (decision != null) 1 else 0) + (if (chat.error != null) 1 else 0)
    val lastText = chat.items.lastOrNull()?.let { it.text.length + it.reasoning.length } ?: 0

    // Follow the tail only while the person is parked at the bottom: scrolling back to re-read a
    // long answer must not fight a per-token scroll command.
    var followTail by remember { mutableStateOf(true) }
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            last == null || (last.index == info.totalItemsCount - 1 && last.offset + last.size <= info.viewportEndOffset)
        }
    }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) followTail = false }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling -> if (!scrolling) followTail = atBottom }
    }
    LaunchedEffect(total, lastText, followTail) {
        if (followTail && total > 0) runCatching { listState.scrollToItem(total - 1, Int.MAX_VALUE) }
    }

    Box(modifier.fillMaxWidth()) {
        if (chat.opening) {
            LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
        val empty = shown.isEmpty() && decision == null && chat.error == null && !chat.sending && !chat.opening
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(shown) { item ->
                ItemView(
                    item, answerAgain = item.id == againOn, running = chat.running || chat.sending,
                    figures = chat.figures[item.id], expectedTokS = expectedTokS, nav = nav,
                )
            }
            if (working || chat.sending) {
                item(key = "working") { WaitingRow(chat.sending, chat.prefill, chat.ragStatus) }
                heavy?.let { h -> item(key = "heavy") { LargeModelNote(h) } }
            }
            decision?.let { d -> item(key = "decision") { DecisionCard(d, nav.openModels) } }
            chat.error?.let { err ->
                item(key = "error") {
                    ErrorCard(err, chat.errorCode, ctxAdvice?.let { it.nCtx to (it.key to it.label) }, nav)
                }
            }
        }
        // Drawn over the (empty) list, so the questions to try take the taps.
        if (empty) EmptyChat(chat.unsupported)
        if (!followTail && !atBottom && total > 0) {
            val scope = rememberCoroutineScope()
            FilledTonalButton(
                shape = Corner,
                // Pinned again at once: the answer goes on streaming under the scroll.
                onClick = { followTail = true; scope.launch { listState.animateScrollToItem(total - 1, Int.MAX_VALUE) } },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
            ) { Text(Words.t("conversation.jump")) }
        }
    }
}

/**
 * The empty conversation: the mark on the ground over the seal's gold hairline, the status in words
 * under it (when all is ready, the promise that nothing leaves the phone), and the question.
 */
@Composable
private fun EmptyChat(unsupported: Boolean) {
    val engine by Engine.state.collectAsStateWithLifecycle()
    val chat by Chat.state.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (unsupported) {
            Text("This engine keeps no conversations.", style = MaterialTheme.typography.titleMedium)
            Text(
                "The server this app started does not offer conversations. Update the app to a build that carries them.",
                style = MaterialTheme.typography.bodyMedium, color = tokens.muted, textAlign = TextAlign.Center,
            )
            return@Column
        }
        val status = rememberConversationStatus()
        // Moe beside the words that say the engine's state.
        StatusLogo(status.mood, 40.dp)
        Spacer(Modifier.height(16.dp))
        Text(
            status.text, style = MaterialTheme.typography.bodyLarge, color = statusColour(status.mood),
            textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(Modifier.height(20.dp))
        Text(Words.t("conversation.welcome"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(Words.t("conversation.welcome.plain"), style = MaterialTheme.typography.bodyLarge, color = tokens.muted, textAlign = TextAlign.Center)
        // Questions to try, once a model can answer them: each is sent as it reads.
        if (engine.ready && !chat.sending && !chat.running) {
            Spacer(Modifier.height(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(Words.t("conversation.try.1"), Words.t("conversation.try.2"), Words.t("conversation.try.3")).forEach { q ->
                    Surface(
                        color = tokens.surface, shape = SheetCorner, border = BorderStroke(1.dp, tokens.line),
                        modifier = Modifier.fillMaxWidth().clip(SheetCorner).clickable { Chat.send(q) },
                    ) {
                        Text(q, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp))
                    }
                }
            }
        }
    }
    }
}

/** Why a send or a run failed, decided on by its code; the fix sits beside it. */
@Composable
private fun ErrorCard(err: String, code: String, ctx: Pair<Int, Pair<String, String>>?, nav: ChatNav) {
    BmoeCard(colour = tokens.errTint, padding = 12.dp) {
        Text(err, color = tokens.text, style = MaterialTheme.typography.bodyMedium)
        val contextFull = code == ApiException.CODE_CONTEXT_FULL
        if (contextFull) {
            Text(
                "The conversation has filled the model's context" + (ctx?.let { " of ${it.first} tokens" } ?: "") + ".",
                style = MaterialTheme.typography.bodySmall, color = tokens.muted,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            when {
                contextFull -> {
                    if (ctx != null) TextButton(onClick = { nav.openSetting(ctx.second.first) }) { Text(Words.t("context.raise", "label" to ctx.second.second)) }
                    TextButton(onClick = { Chat.newConversation() }) { Text(Words.t("conversation.new")) }
                }
                code == ApiException.CODE_NO_MODEL -> TextButton(onClick = nav.openModels) { Text("Models") }
            }
            TextButton(onClick = { Chat.clearError() }) { Text(Words.t("action.dismiss")) }
        }
    }
}

/** A decision's answer: every option with the probability the model put on it, the pick in bold. */
@Composable
private fun DecisionCard(d: io.bigmoeonedge.app.engine.DecisionUi, onOpenModels: () -> Unit) {
    BmoeCard(padding = 12.dp) {
        Text("Choose: " + d.question, style = MaterialTheme.typography.titleSmall)
        when {
            d.running -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Reading the options…", style = MaterialTheme.typography.bodySmall, color = tokens.muted)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { Decisions.stop() }) { Text("Stop") }
            }
            d.error != null -> {
                Text(d.error, color = tokens.err, style = MaterialTheme.typography.bodySmall)
                if (d.errorCode == ApiException.CODE_NO_MODEL) TextButton(onClick = onOpenModels) { Text("Models") }
            }
            else -> d.scores.forEachIndexed { i, c ->
                val picked = i == d.best
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${c.label}) ${c.text}", style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    LinearProgressIndicator(
                        progress = { c.prob.toFloat().coerceIn(0f, 1f) }, color = if (picked) tokens.accent else tokens.muted,
                        trackColor = tokens.surface2, modifier = Modifier.width(72.dp).height(6.dp),
                    )
                    Text(String.format(Locale.US, "%.0f%%", 100.0 * c.prob), style = FigureStyle, modifier = Modifier.width(40.dp))
                }
            }
        }
        if (d.metrics.isNotEmpty()) Text(d.metrics, style = CodeStyle.copy(fontSize = 11.sp), color = tokens.muted)
        if (!d.running) Row { Spacer(Modifier.weight(1f)); TextButton(onClick = { Decisions.dismiss() }) { Text(Words.t("action.dismiss")) } }
    }
}

/**
 * The composer: the live line while the engine works, then the images going with the next message,
 * the prompt and Send, or Stop while an answer is written. The "+" menu holds the other ways in: a
 * question with options to choose from, an image from the photos, a photo taken now.
 */
@Composable
private fun Composer() {
    val chat by Chat.state.collectAsStateWithLifecycle()
    val decision by Decisions.state.collectAsStateWithLifecycle()
    val engine by Engine.state.collectAsStateWithLifecycle()
    // DarkProof voice: the switch for replies read aloud, and the microphone listening.
    val voiceOn by Voice.enabled.collectAsStateWithLifecycle()
    val listening by Voice.listening.collectAsStateWithLifecycle()
    // DarkProof voice: a hands-free call is on.
    val inCall by Call.active.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var prompt by rememberSaveable { mutableStateOf("") }
    var choose by rememberSaveable { mutableStateOf(false) }
    var optionsText by rememberSaveable { mutableStateOf("") }
    // The images going with the next message, as the data URLs they will be sent as. Not saved
    // across a process death: a few photos are more than a saved state may hold.
    var images by remember { mutableStateOf(listOf<String>()) }
    var imageError by remember { mutableStateOf("") }
    // Vocal MOE: the file picked with "File", read into the labelled block that goes before the
    // question (a text file, or a PDF's text); a scanned PDF goes as its pages, in [images].
    var fileBlock by remember { mutableStateOf<String?>(null) }
    var fileName by remember { mutableStateOf("") }
    var fileNotice by remember { mutableStateOf("") }
    var analyzing by remember { mutableStateOf(false) }
    // Vocal MOE: the page images a scanned PDF put in [images], so removing its chip removes them.
    var filePages by remember { mutableStateOf(listOf<String>()) }
    // DarkProof voice: why the microphone could not listen, under the image line.
    var voiceError by remember { mutableStateOf("") }
    // Where the camera writes: kept across the camera activity, which may have this one killed meanwhile.
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }
    // Thinking for this message, as the web composer has it: null follows the setting, and the
    // toggle is offered only when the loaded model can think at all.
    var think by rememberSaveable { mutableStateOf<Boolean?>(null) }

    // The bytes are read off the main thread (a photo is megabytes); the rules (how many, how
    // large, images only: the web composer's, in ImageAttachments) and every write of the screen's
    // state run on it. Of a pick with several refusals the first reason stays under the thumbnails,
    // and nothing past the count limit is read: the rule the three UIs share.
    fun attach(uris: List<Uri>, deleteAfter: Boolean = false) {
        if (uris.isEmpty()) return
        scope.launch {
            imageError = ""
            for (uri in uris) {
                if (images.size >= ImageAttachments.MAX_IMAGES) {
                    if (imageError.isEmpty()) imageError = ImageAttachments.accept(ImageAttachments.DEFAULT_MIME, 0, images.size).orEmpty()
                    if (deleteAfter) withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.delete(uri, null, null) } }
                    break
                }
                val (mime, bytes) = withContext(Dispatchers.IO) {
                    val mime = ctx.contentResolver.getType(uri)
                    // DarkProof: sent at the size Settings > Images asks for (a camera photo is shrunk
                    // and turned upright here), so a larger original may be read before it is.
                    val longSide = ImageDetailPrefs.get(ctx).longSide
                    val limit = if (longSide > 0) 3 * ImageAttachments.MAX_BYTES else ImageAttachments.MAX_BYTES
                    val raw = runCatching { ctx.contentResolver.openInputStream(uri)?.use { readUpTo(it, limit + 1) } }.getOrNull()
                    if (deleteAfter) runCatching { ctx.contentResolver.delete(uri, null, null) }
                    if (raw == null || raw.size > limit || mime?.startsWith("image/") != true) mime to raw
                    else ImageShrink.shrink(mime, raw, longSide)
                }
                val why = if (bytes == null) Words.t("composer.image.unreadable") else ImageAttachments.accept(mime, bytes.size.toLong(), images.size)
                if (why != null) {
                    if (imageError.isEmpty()) imageError = why
                    continue
                }
                images = images + ImageAttachments.dataUrl(mime, bytes!!)
            }
        }
    }

    // Vocal MOE: the system file picker, for a text file or a PDF; no storage permission.
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            analyzing = true
            imageError = ""
            fileNotice = ""
            val m = Engine.state.value.info?.model
            // What the conversation holds already: the last answer's context use, when it is known.
            val used = chat.items.asReversed().firstNotNullOfOrNull { chat.figures[it.id]?.summary?.optInt("n_past", -1)?.takeIf { n -> n >= 0 } } ?: -1
            val budget = FileAttachments.charBudget(m?.nCtx ?: 0, used)
            val slots = ImageAttachments.MAX_IMAGES - images.size
            val longSide = ImageDetailPrefs.get(ctx).longSide
            val result = withContext(Dispatchers.IO) {
                DocumentFiles.read(ctx, uri, budget, m?.vision == true, slots, longSide)
            }
            when (result) {
                is DocumentFiles.Result.Text -> {
                    images = images - filePages.toSet()
                    filePages = emptyList()
                    fileBlock = result.block
                    fileName = result.name
                    if (result.truncated) fileNotice = "\"" + result.name + "\" was cut to fit the model's context."
                }
                is DocumentFiles.Result.Pages -> {
                    images = (images - filePages.toSet()) + result.images
                    filePages = result.images
                    fileBlock = null
                    fileName = result.name
                    fileNotice = if (result.pagesTotal > result.images.size) {
                        "\"" + result.name + "\" is a scanned PDF: its first ${result.images.size} of ${result.pagesTotal} pages go as images."
                    } else {
                        "\"" + result.name + "\" is a scanned PDF: its pages go as images."
                    }
                }
                is DocumentFiles.Result.Error -> imageError = result.message
            }
            analyzing = false
        }
    }

    // The system photo picker: several at once, image types only, and no storage permission.
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ImageAttachments.MAX_IMAGES)) { uris ->
        attach(uris)
    }
    // The camera app writes into this app's cache through the FileProvider; the bytes are read
    // into the message and the file dropped. The contract needs no CAMERA permission.
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val uri = cameraUri?.let(Uri::parse)
        cameraUri = null
        if (uri != null) {
            if (taken) attach(listOf(uri), deleteAfter = true) else runCatching { ctx.contentResolver.delete(uri, null, null) }
        }
    }
    fun capture() {
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", File(dir, "capture-${System.currentTimeMillis()}.jpg"))
        cameraUri = uri.toString()
        try {
            takePicture.launch(uri)
        } catch (_: ActivityNotFoundException) {
            cameraUri = null
            imageError = "No camera app is installed"
        }
    }

    // DarkProof voice: what was heard goes the Send button's way (the same Chat.send); a send not
    // taken puts the words in the field, with the images, so nothing is lost. The typed prompt is left alone.
    fun sendHeard(text: String) {
        val attached = images
        val file = fileBlock
        val fileLabel = fileName
        val notice = fileNotice
        val pages = filePages
        images = emptyList()
        imageError = ""
        fileBlock = null
        fileName = ""
        fileNotice = ""
        filePages = emptyList()
        Chat.send(FileAttachments.compose(listOfNotNull(file), text), attached) { ok ->
            if (!ok) scope.launch {
                prompt = text
                images = attached
                fileBlock = file
                fileName = fileLabel
                fileNotice = notice
                filePages = pages
                // DarkProof voice: a call ends when its words were not taken.
                Call.hangUp()
            }
        }
    }
    fun listen() {
        Voice.startListening(ctx, onText = { text -> sendHeard(text) }, onProblem = { voiceError = it })
    }
    // DarkProof voice: a call sends what it hears the same way.
    fun startCall() {
        Call.start(ctx, send = { sendHeard(it) }, problem = { voiceError = it })
    }
    // DarkProof voice: whether the permission asked was for a call (else for the microphone).
    var callAsked by remember { mutableStateOf(false) }
    // DarkProof voice: the Bluetooth permission (Android 12+) for a headset's microphone, asked once after the microphone's; denied, the phone's mic is used.
    var btForCall by remember { mutableStateOf(false) }
    val askBt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        if (btForCall) startCall() else listen()
        btForCall = false
    }
    fun proceed(call: Boolean) {
        if (Voice.needsBtPermission(ctx)) {
            Voice.markBtAsked(ctx)
            btForCall = call
            askBt.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else if (call) startCall() else listen()
    }
    // DarkProof voice: the microphone permission, asked the first time the microphone is tapped.
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) proceed(callAsked) else voiceError = "Microphone permission is required for voice input."
        callAsked = false
    }
    // DarkProof voice: Whisper listens in its own pop-up; what it returns goes back to Voice.
    val whisperPopup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        Voice.whisperResult(r.resultCode, r.data)
    }
    DisposableEffect(whisperPopup) {
        Voice.whisperLaunch = { whisperPopup.launch(it) }
        onDispose { Voice.whisperLaunch = null }
    }
    // DarkProof voice: the microphone: stop while listening, else listen (asking for the permission first).
    fun mic() {
        voiceError = ""
        if (listening) {
            Voice.stopListening()
        } else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            proceed(false)
        }
    }
    // DarkProof voice: the handset: hang up during a call, else start one (asking for the permission first).
    fun call() {
        voiceError = ""
        if (inCall) {
            Call.hangUp()
        } else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            callAsked = true
            askMic.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            proceed(true)
        }
    }
    // DarkProof voice: leaving the screen stops listening, and ends a call.
    DisposableEffect(Unit) { onDispose { Call.hangUp(); Voice.stopListening() } }
    // DarkProof voice: the screen stays on for the length of a call.
    val view = LocalView.current
    DisposableEffect(inCall) {
        view.keepScreenOn = inCall
        onDispose { view.keepScreenOn = false }
    }

    // A sheet with a field's edge: where the next message is written.
    Surface(
        color = tokens.surface, shape = SheetCorner, border = BorderStroke(1.dp, tokens.lineStrong),
        modifier = Modifier.fillMaxWidth().imePadding().padding(horizontal = 12.dp).padding(top = 4.dp, bottom = 10.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (choose) {
                OutlinedTextField(
                    value = optionsText, onValueChange = { optionsText = it },
                    label = { Text(Words.t("choose.options")) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp), minLines = 2, maxLines = 6,
                )
            }
            if (images.isNotEmpty() || fileName.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    images.forEachIndexed { i, src ->
                        Box {
                            ImageThumb(src, ComposerThumb)
                            FilledIconButton(
                                onClick = { images = images.filterIndexed { k, _ -> k != i } },
                                modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(20.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = tokens.surface, contentColor = tokens.text),
                            ) { Icon(Icons.Filled.Close, contentDescription = Words.t("composer.image.remove"), Modifier.size(14.dp)) }
                        }
                    }
                    // Vocal MOE: the file going with the next message, removed with its x.
                    if (fileName.isNotEmpty()) {
                        Surface(
                            shape = Corner, color = tokens.surface2, border = BorderStroke(1.dp, tokens.line),
                            modifier = Modifier.height(ComposerThumb),
                        ) {
                            Row(Modifier.padding(start = 12.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(fileName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
                                IconButton(onClick = { images = images - filePages.toSet(); filePages = emptyList(); fileBlock = null; fileName = ""; fileNotice = "" }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "Remove file", Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }
            // Vocal MOE: while a picked file is read, and a cut file or a scanned PDF's pages.
            if (analyzing) {
                Text("Analyzing document…", style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp))
            }
            if (fileNotice.isNotEmpty()) {
                Text(fileNotice, style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp))
            }
            // While a model loads, the composer says when it can be used rather than that nothing is loaded.
            if (engine.loading) {
                Text(Words.t("composer.loading"), style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 8.dp))
            }
            if (imageError.isNotEmpty()) {
                Text(imageError, color = tokens.err, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp))
            }
            // DarkProof voice: why the microphone could not listen.
            if (voiceError.isNotEmpty()) {
                Text(voiceError, color = tokens.err, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp))
            }
            var more by remember { mutableStateOf(false) }
            // Whether an image can go: the loaded model reads them (GET /api/info, model.vision).
            // The entries stay, disabled, with the reason: the feature is learnt by seeing it.
            val model = engine.info?.model
            val imageWhy = when {
                choose -> Words.t("composer.image.choose")
                !engine.ready || model == null -> Words.t("composer.image.noModel")
                !model.vision -> Words.t("composer.image.noVision")
                else -> null
            }
            val canThink = engine.ready && model != null && model.thinkCtl != "none"
            val thinkDefault = engine.config?.value("think") != false
            val thinking = think ?: thinkDefault
            // The sheet is the field's edge: the field itself draws none. It has the sheet's whole
            // width, with the controls on a line below, as the web and iOS composers lay it out: on a
            // phone, + and Send (or Stop) beside it left the words a third of the screen.
            TextField(
                value = prompt,
                onValueChange = { prompt = it },
                placeholder = { Text(if (choose) Words.t("choose.question") else Words.t("composer.label")) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp).padding(top = 4.dp),
                maxLines = 6,
                shape = Corner,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Filled.Add, contentDescription = Words.t("composer.more")) }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(
                            text = { Text(if (choose) Words.t("choose.off") else Words.t("choose.toggle")) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_checklist), null) },
                            onClick = { choose = !choose; more = false },
                        )
                        if (canThink && !choose) {
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(Words.t("composer.think"))
                                        Text(Words.t("composer.think.hint"), style = MaterialTheme.typography.bodySmall, color = tokens.muted)
                                    }
                                },
                                trailingIcon = { Switch(checked = thinking, onCheckedChange = null) },
                                onClick = { think = !thinking },
                            )
                        }
                        HorizontalDivider(color = tokens.line)
                        DropdownMenuItem(
                            text = { Text(Words.t("composer.image")) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_image), null) },
                            enabled = imageWhy == null,
                            onClick = { more = false; pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        )
                        DropdownMenuItem(
                            text = { Text(Words.t("composer.camera")) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_photo_camera), null) },
                            enabled = imageWhy == null,
                            onClick = { more = false; capture() },
                        )
                        // Vocal MOE: a text file or a PDF, for every model.
                        DropdownMenuItem(
                            text = { Text("File") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_description), null) },
                            enabled = !choose && !analyzing,
                            onClick = { more = false; pickFile.launch(FileAttachments.PICKER_TYPES) },
                        )
                        // Vocal MOE: off (the default), chat never searches the indexed documents; on, it does.
                        DropdownMenuItem(
                            text = { Text("Include documents") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_description), null) },
                            trailingIcon = { Switch(checked = chat.includeDocuments, onCheckedChange = null) },
                            onClick = { Chat.setIncludeDocuments(!chat.includeDocuments) },
                        )
                        if (imageWhy != null) {
                            Text(
                                imageWhy, style = MaterialTheme.typography.bodySmall, color = tokens.muted,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).widthIn(max = 240.dp),
                            )
                        }
                    }
                }
                // DarkProof voice: replies read aloud, on or off (off by default).
                IconButton(onClick = { Voice.setEnabled(ctx, !voiceOn) }) {
                    Icon(
                        painterResource(if (voiceOn) R.drawable.ic_volume_up else R.drawable.ic_volume_off),
                        contentDescription = if (voiceOn) "Voice replies on" else "Voice replies off",
                        tint = if (voiceOn) tokens.text else tokens.muted,
                    )
                }
                // Said beside +, as the web says it, only when this message differs from the setting.
                if (canThink && !choose && think != null && think != thinkDefault) {
                    Text(if (thinking) Words.t("composer.think") else Words.t("composer.think.off"), style = MaterialTheme.typography.bodySmall, color = tokens.muted)
                }
                Spacer(Modifier.weight(1f))
                // DarkProof voice: the handset, usable when Send would be; during a call, hang up.
                if (inCall) {
                    FilledIconButton(onClick = { call() }, colors = primaryIconButtonColors()) {
                        Icon(painterResource(R.drawable.ic_call_end), contentDescription = "Hang up")
                    }
                } else {
                    IconButton(
                        onClick = { call() },
                        enabled = engine.serverUp && !chat.sending && !chat.running && decision?.running != true && !choose,
                    ) { Icon(painterResource(R.drawable.ic_call), contentDescription = "Start a voice call") }
                }
                // DarkProof voice: the microphone, usable when Send would be; while listening, a stop to cancel.
                // During a call the call has the microphone.
                if (listening && !inCall) {
                    FilledIconButton(onClick = { mic() }, colors = primaryIconButtonColors()) {
                        Icon(painterResource(R.drawable.ic_stop), contentDescription = "Stop listening")
                    }
                } else {
                    IconButton(
                        onClick = { mic() },
                        enabled = !inCall && engine.serverUp && !chat.sending && !chat.running && decision?.running != true && !choose,
                    ) { Icon(painterResource(R.drawable.ic_mic), contentDescription = "Speak") }
                }
                if (chat.running) {
                    // DarkProof voice: Stop also silences the voice, and the cut-off reply is not read.
                    FilledTonalButton(onClick = { Voice.onUserStopped(); Chat.stop() }, shape = Corner, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(Words.t("composer.stop")) }
                } else {
                    val options = if (choose) Decide.parseOptions(optionsText) else emptyList()
                    FilledIconButton(
                        shape = Corner,
                        colors = primaryIconButtonColors(),
                        onClick = {
                            // Drop focus so the keyboard retracts: the answer streams into the space it covered.
                            focus.clearFocus()
                            if (choose) {
                                Decisions.choose(prompt, options)
                                prompt = ""
                            } else {
                                val text = prompt
                                val attached = images
                                val file = fileBlock
                                val fileLabel = fileName
                                val notice = fileNotice
                                val pages = filePages
                                prompt = ""
                                images = emptyList()
                                imageError = ""
                                fileBlock = null
                                fileName = ""
                                fileNotice = ""
                                filePages = emptyList()
                                // Not taken: what was to go comes back, and the error card says why.
                                // The store answers from its own thread; the screen's state is written on Main.
                                Chat.send(FileAttachments.compose(listOfNotNull(file), text), attached, if (canThink) thinking else null) { ok ->
                                    if (!ok) scope.launch {
                                        prompt = text
                                        images = attached
                                        fileBlock = file
                                        fileName = fileLabel
                                        fileNotice = notice
                                        filePages = pages
                                    }
                                }
                            }
                        },
                        enabled = (prompt.isNotBlank() || ((images.isNotEmpty() || fileBlock != null) && !choose)) && !analyzing && engine.serverUp && !chat.sending &&
                            decision?.running != true && (!choose || options.size >= 2),
                    ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = if (choose) Words.t("choose.send") else Words.t("composer.send")) }
                }
            }
        }
    }
}

/** The thumbnail of an image waiting to be sent: smaller than in the transcript, it sits above the keyboard. */
private val ComposerThumb = 64.dp

/** Up to [limit] bytes of [input]: a file past the largest image allowed is refused without being read whole. */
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

/**
 * Where the answer will be, before its first word: the logo breathing, a few words on the stage,
 * and while the prompt is read a thin bar that fills with the engine's own count ([Prefill]). No
 * figure: what a person needs on a long read is to see it move (the web UI's `Waiting`).
 */
@Composable
private fun WaitingRow(sending: Boolean, prefill: Prefill?, ragStatus: RagStatus? = null) {
    val engine by Engine.state.collectAsStateWithLifecycle()
    val loading = engine.info?.state.let { it == "loading" || it == "planning" }
    val reading = prefill?.reading == true
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(reading) {
        long = false
        if (reading) {
            kotlinx.coroutines.delay(Prefill.LONG_READ_MS)
            long = true
        }
    }
    val share by androidx.compose.animation.core.animateFloatAsState(prefill?.share ?: 0f, label = "read")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        WaitingLogo(28.dp)
        Column(Modifier.widthIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // One order on every UI: a model still loading, the message on its way, the prompt
            // read, then the wait for the first word.
            val words = when {
                loading -> Words.t("buddy.loading")
                ragStatus != null -> ragStatus.message
                sending -> Words.t("waiting.sending")
                reading -> if (long) Words.t("waiting.readingLong") else Words.t("waiting.reading")
                else -> Words.t("buddy.thinking")
            }
            Text(words, style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (prefill?.worthABar == true) {
                LinearProgressIndicator(
                    progress = { share }, modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = tokens.seal, trackColor = tokens.line, drawStopIndicator = {},
                )
            }
        }
    }
}

/** The bar's title: the conversation's (or "New chat"), and under it the model answering, if one is. */
@Composable
private fun ChatTitle(title: String?, model: String?) {
    Column {
        Text(title?.ifEmpty { null } ?: Words.t("conversation.new"), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        if (model != null) {
            Text(model, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = tokens.onShellMuted)
        }
    }
}
