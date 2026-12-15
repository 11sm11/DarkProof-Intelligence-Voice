package io.bigmoeonedge.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.bigmoeonedge.app.voice.Voice

/**
 * DarkProof voice: Settings > Input/Output Audio: which engine reads a reply aloud and which one
 * hears the microphone. Defaults keep the voice as it was: SherpaTTS out, the phone's recognizer in.
 * Laid out like Settings > Images (ImageSettings.kt).
 */
@Composable
fun VoiceSection(open: Boolean, onToggle: () -> Unit) {
    val ctx = LocalContext.current
    val tts by Voice.ttsEngine.collectAsStateWithLifecycle()
    val stt by Voice.sttEngine.collectAsStateWithLifecycle()
    val stream by Voice.streamOutput.collectAsStateWithLifecycle()
    val btMic by Voice.btMic.collectAsStateWithLifecycle()
    BmoeCard(padding = 12.dp) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Input/Output Audio", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                Text(
                    "${Voice.ttsName(tts)} · ${if (stt == Voice.STT_WHISPER) "Whisper" else "Android"}",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                Text(if (open) "v" else ">", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Hint("The voice that reads replies, and the ear behind the microphone.")
        }
        if (!open) return@BmoeCard
        Text("Voice output", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        VoiceChoice("SherpaTTS (default)", "On this phone. Speaks in the voice picked in the SherpaTTS app.", tts == Voice.SHERPA_ENGINE) {
            Voice.setTtsEngine(ctx, Voice.SHERPA_ENGINE)
        }
        VoiceChoice("Google Speech", "Google's engine. Some voices are made on Google's servers.", tts == Voice.GOOGLE_TTS) {
            Voice.setTtsEngine(ctx, Voice.GOOGLE_TTS)
        }
        SwitchRow(
            "Stream voice output",
            "Start reading while the reply is still being written, sentence by sentence. Off: the reply is read once it is finished.",
            stream,
        ) { Voice.setStreamOutput(ctx, it) }
        Text("Voice input", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        VoiceChoice("Android default", "The phone's own recognizer. On most phones that is Google's.", stt == Voice.STT_ANDROID) {
            Voice.setSttEngine(ctx, Voice.STT_ANDROID)
        }
        VoiceChoice("Whisper", "On this phone, through the Whisper app (F-Droid). Fetches its model once, then works offline.", stt == Voice.STT_WHISPER) {
            Voice.setSttEngine(ctx, Voice.STT_WHISPER)
        }
        SwitchRow(
            "Use Bluetooth headset mic",
            "Listen through a connected Bluetooth headset's microphone. With none connected, the phone's microphone is used.",
            btMic,
        ) { Voice.setBtMic(ctx, it) }
        Hint(VOICE_PRIVACY)
    }
}

/** What leaves the phone, said where the engines are picked. */
internal const val VOICE_PRIVACY =
    "Google's engines may send your voice, and the replies read to you, to Google. " +
        "For voice that never leaves this phone: SherpaTTS out, Whisper in."

@Composable
private fun VoiceChoice(label: String, help: String, selected: Boolean, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton) { if (!selected) onPick() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp)
            Text(help, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
