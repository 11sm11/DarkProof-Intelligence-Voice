package io.bigmoeonedge.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.bigmoeonedge.app.tools.CustomTool
import io.bigmoeonedge.app.tools.CustomTools
import io.bigmoeonedge.app.tools.PhoneTools
import io.bigmoeonedge.app.tools.ToolApprovals
import io.bigmoeonedge.app.tools.ToolPrefs
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * DarkProof: Settings > Tools: what the model may use, how web search runs, and the tools it made
 * or installed. Every change applies to the next message (the engine asks for the list each round).
 */
@Composable
fun ToolsSection(open: Boolean, onToggle: () -> Unit) {
    val ctx = LocalContext.current
    val tick by ToolPrefs.changes.collectAsStateWithLifecycle()
    val toolsTick by CustomTools.changes.collectAsStateWithLifecycle()
    val master = remember(tick) { ToolPrefs.master(ctx) }
    // Permission results land here; the switch turns on only once Android said yes.
    var pendingKey by remember { mutableStateOf("") }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.any { it }) ToolPrefs.setOn(ctx, pendingKey, true)
        pendingKey = ""
    }
    BmoeCard(padding = 12.dp) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tools", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                Text(if (master) "on" else "off", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(if (open) "v" else ">", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Hint("What the model may use while it answers: the web, this phone, and tools it writes or installs.")
        }
        if (!open) return@BmoeCard
        SwitchRow("Let the model use tools", "Off: plain chat, as before, with the shortest prompt.", master) { ToolPrefs.setMaster(ctx, it) }
        if (!master) return@BmoeCard

        HorizontalDivider(color = tokens.line)
        Text("Web", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        if (io.bigmoeonedge.app.BuildConfig.PRIVATE_EDITION) {
            Hint("Private edition: off until you switch it on. Only what you switch on here reaches the internet.")
        }
        val web = remember(tick) { ToolPrefs.on(ctx, ToolPrefs.WEB) }
        SwitchRow("Search the web and read pages", "Queries go to the search service below; pages are read from their sites.", web) {
            ToolPrefs.setOn(ctx, ToolPrefs.WEB, it)
        }
        if (web) {
            val provider = remember(tick) { ToolPrefs.provider(ctx) }
            val idx = ToolPrefs.PROVIDERS.indexOfFirst { it.first == provider }.coerceAtLeast(0)
            LabeledDropdown("Search with", ToolPrefs.PROVIDERS.map { it.second }, idx) { ToolPrefs.setProvider(ctx, ToolPrefs.PROVIDERS[it].first) }
            when (provider) {
                ToolPrefs.BRAVE -> SecretField(ToolPrefs.BRAVE, "Brave Search API key", "From api-dashboard.search.brave.com (a free plan exists).")
                ToolPrefs.TAVILY -> SecretField(ToolPrefs.TAVILY, "Tavily API key", "From app.tavily.com (a free plan exists).")
                ToolPrefs.SEARXNG -> SecretField(ToolPrefs.SEARXNG, "SearXNG address", "Like http://192.168.1.20:8888 - JSON output must be enabled on the server.", secret = false)
                else -> Hint("No account or key. If it fails, Wikipedia is searched instead.")
            }
        }

        HorizontalDivider(color = tokens.line)
        Text("This phone", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Hint("What these read goes only to the model on this phone. Each asks Android for permission when switched on.")
        SwitchRow("Device info", "Model, chip, memory, storage, battery, network, time.", remember(tick) { ToolPrefs.on(ctx, ToolPrefs.DEVICE) }) {
            ToolPrefs.setOn(ctx, ToolPrefs.DEVICE, it)
        }
        val loc = remember(tick) { ToolPrefs.on(ctx, ToolPrefs.LOCATION) && PhoneTools.hasLocation(ctx) }
        SwitchRow("Location", "Where you are, when you ask (\"weather here\", \"what's near me\").", loc) { on ->
            if (!on) ToolPrefs.setOn(ctx, ToolPrefs.LOCATION, false)
            else if (PhoneTools.hasLocation(ctx)) ToolPrefs.setOn(ctx, ToolPrefs.LOCATION, true)
            else {
                pendingKey = ToolPrefs.LOCATION
                askPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }
        }
        val cal = remember(tick) { ToolPrefs.on(ctx, ToolPrefs.CALENDAR) && PhoneTools.hasCalendar(ctx) }
        SwitchRow("Calendar (read-only)", "Your events, when you ask about your schedule.", cal) { on ->
            if (!on) ToolPrefs.setOn(ctx, ToolPrefs.CALENDAR, false)
            else if (PhoneTools.hasCalendar(ctx)) ToolPrefs.setOn(ctx, ToolPrefs.CALENDAR, true)
            else {
                pendingKey = ToolPrefs.CALENDAR
                askPermission.launch(arrayOf(Manifest.permission.READ_CALENDAR))
            }
        }
        SwitchRow("Clipboard", "The text you copied, when you say \"this\" or \"what I copied\".", remember(tick) { ToolPrefs.on(ctx, ToolPrefs.CLIPBOARD) }) {
            ToolPrefs.setOn(ctx, ToolPrefs.CLIPBOARD, it)
        }
        Hint("Photos: attach one or take a picture in the chat; a model that can see reads it.")

        HorizontalDivider(color = tokens.line)
        Text("YouTube", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        SwitchRow(
            "YouTube captions",
            "The transcript of a YouTube video, when you give the model a link. Built in, off until you switch it on; reads youtube.com.",
            remember(tick) { ToolPrefs.on(ctx, ToolPrefs.YOUTUBE_CAPTIONS) },
        ) { ToolPrefs.setOn(ctx, ToolPrefs.YOUTUBE_CAPTIONS, it) }

        HorizontalDivider(color = tokens.line)
        Text("Tools the model adds", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        val custom = remember(tick) { ToolPrefs.on(ctx, ToolPrefs.CUSTOM) }
        SwitchRow(
            "Let the model write and install tools",
            "Small JavaScript tools for web APIs (weather, prices, ...). You see the code and the sites each may reach, and approve it first. They run in a sandbox with no access to your phone.",
            custom,
        ) { ToolPrefs.setOn(ctx, ToolPrefs.CUSTOM, it) }
        val list = remember(toolsTick) { CustomTools.all(ctx) }
        if (list.isEmpty()) Hint("None yet. Ask for something no tool covers, like \"what's the gold price\", and the model can add one.")
        list.forEach { t -> CustomToolRow(t) }
        ImportToolButton()
    }
}

/**
 * DarkProof: Settings > Tools: "Import tool" picks a tool's JSON file with the system file picker
 * and saves it into the private tools folder, checked like a tool the model writes (CustomTool.parse
 * and ScriptRunner.check). Saved with CustomTools.save, it is listed and offered from the next message.
 */
@Composable
private fun ImportToolButton() {
    val ctx = LocalContext.current
    var message by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        message = try {
            val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: throw IllegalArgumentException("the file could not be read")
            val o = runCatching { JSONObject(text) }.getOrElse { throw IllegalArgumentException("the file is not a tool's JSON definition") }
            val t = CustomTool.parse(o, "imported from a file")
            io.bigmoeonedge.app.tools.ScriptRunner.check(t.code)?.let { throw IllegalArgumentException(it) }
            CustomTools.save(ctx, t.copy(added = if (t.added > 0) t.added else System.currentTimeMillis()))
            "Imported the tool ${t.name}."
        } catch (e: Exception) {
            "Not imported: ${e.message ?: e.javaClass.simpleName}."
        }
    }
    TextButton(onClick = { picker.launch(arrayOf("application/json")) }, shape = Corner) { Text("Import tool") }
    if (message.isNotEmpty()) Hint(message)
}

@Composable
private fun SecretField(name: String, label: String, help: String, secret: Boolean = true) {
    val ctx = LocalContext.current
    var value by remember(name) { mutableStateOf(ToolPrefs.secret(ctx, name)) }
    OutlinedTextField(
        value = value,
        onValueChange = { value = it; ToolPrefs.setSecret(ctx, name, it) },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    Hint("$help Kept on this phone only.")
}

@Composable
private fun CustomToolRow(t: CustomTool) {
    val ctx = LocalContext.current
    var open by remember(t.name) { mutableStateOf(false) }
    var confirmDelete by remember(t.name) { mutableStateOf(false) }
    Surface(color = tokens.surface2, shape = Corner, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { open = !open }) {
                    Text(t.name, fontWeight = FontWeight.Bold, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                    Text(t.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (open) 10 else 2)
                }
                Switch(checked = t.enabled, onCheckedChange = { CustomTools.setEnabled(ctx, t.name, it) })
            }
            if (open) {
                Hint("Version ${t.version} · added ${DateFormat.getDateInstance().format(Date(t.added))} · ${t.source}")
                Hint("May reach: " + t.hosts.ifEmpty { listOf("no website") }.joinToString())
                CodeBox(t.code)
                TextButton(onClick = { confirmDelete = true }, shape = Corner) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${t.name}?") },
            text = { Text("The model can no longer use it. It can add it again only with your approval.", fontSize = 13.sp) },
            confirmButton = { TextButton(onClick = { CustomTools.delete(ctx, t.name); confirmDelete = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun CodeBox(code: String) {
    Surface(color = tokens.surface, shape = Corner, modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
        SelectionContainer {
            Text(
                code, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = tokens.text,
                modifier = Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp),
            )
        }
    }
}

/**
 * DarkProof: the model asks to add a tool; shown over any screen until answered (ToolApprovals).
 * Says what it does, where it came from, every site it may reach, and the whole code.
 */
@Composable
fun ToolApprovalDialog() {
    val queue by ToolApprovals.queue.collectAsStateWithLifecycle()
    val ask = queue.firstOrNull() ?: return
    val t = ask.tool
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (ask.replaces != null) "Update the tool ${t.name}?" else "Add the tool ${t.name}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t.description, fontSize = 14.sp)
                Text("From: ${ask.origin}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "May reach: " + t.hosts.ifEmpty { listOf("no website (works offline)") }.joinToString(),
                    fontSize = 13.sp, fontWeight = FontWeight.Bold,
                )
                if (ask.replaces != null) Hint("It replaces version ${ask.replaces.version}.")
                Hint("It runs in a sandbox: no access to your files, contacts, location or other apps; only the sites above.")
                CodeBox(t.code)
            }
        },
        confirmButton = { Button(onClick = { ToolApprovals.answer(ask.id, true) }, shape = Corner, colors = primaryButtonColors()) { Text("Allow") } },
        dismissButton = { TextButton(onClick = { ToolApprovals.answer(ask.id, false) }) { Text("Decline") } },
    )
}
