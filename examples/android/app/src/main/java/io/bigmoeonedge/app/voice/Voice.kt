package io.bigmoeonedge.app.voice

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import io.bigmoeonedge.app.chat.Chat
import io.bigmoeonedge.app.chat.ChatItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * DarkProof voice: the chat's optional voice. Speech to text through the phone's own recognizer
 * (SpeechRecognizer), and finished replies read aloud through SherpaTTS used as the Android system
 * TTS engine (package [SHERPA_ENGINE]), the way the reference helper (AtlasBigMoeAndroid) does it.
 * The voice is the one picked inside the SherpaTTS app: no language, voice or speaker is set here.
 * Off by default: a person who never taps the controls gets the app exactly as before.
 * Settings > Input/Output Audio may pick Google's TTS engine instead, and Whisper (on the phone) for
 * the words heard.
 */
object Voice {
    const val SHERPA_ENGINE = "org.woheller69.ttsengine"
    // DarkProof voice: Settings > Input/Output Audio. The reply's voice: SherpaTTS (default) or Google's engine.
    const val GOOGLE_TTS = "com.google.android.tts"
    // The words heard: the phone's own recognizer (default) or Whisper, on the phone, through the
    // Whisper app's RecognitionService (F-Droid org.woheller69.whisper, com.whispertflite.WhisperRecognitionService).
    const val STT_ANDROID = "android"
    const val STT_WHISPER = "whisper"
    const val WHISPER_PACKAGE = "org.woheller69.whisper"
    // Whisper's own recognize screen (manifest .WhisperRecognizeActivity, namespace com.whispertflite): RECOGNIZE_SPEECH, a result for the caller.
    const val WHISPER_ACTIVITY = "com.whispertflite.WhisperRecognizeActivity"

    private const val PREFS = "darkproof_voice"
    private const val KEY_ON = "voice_on"
    private const val KEY_TTS = "tts_engine"
    private const val KEY_STT = "stt_engine"
    /** How long a finished reply waits before it is read: a tool round starts again within it. */
    private const val SETTLE_MS = 400L
    // DarkProof voice: after the last recognizer is destroyed (and the beep and the reply have ended), before a new one listens.
    private const val RECOGNIZER_SETTLE_MS = 350L

    private val _enabled = MutableStateFlow(false)
    /** Replies read aloud: the switch in the composer, default off. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private val _listening = MutableStateFlow(false)
    val listening: StateFlow<Boolean> = _listening.asStateFlow()

    // DarkProof voice: call mode (Call.kt) waits on this: one more each time a finished reply has been
    // read to its last chunk, or turned out to have nothing to read; [TurnEnd.problem] when the voice could not speak.
    data class TurnEnd(val seq: Long = 0, val problem: String? = null)
    private val _turnEnd = MutableStateFlow(TurnEnd())
    val turnEnd: StateFlow<TurnEnd> = _turnEnd.asStateFlow()
    private fun turnDone(problem: String? = null) = _turnEnd.update { TurnEnd(it.seq + 1, problem) }

    private val _ttsEngine = MutableStateFlow(SHERPA_ENGINE)
    /** The TTS engine's package: [SHERPA_ENGINE] unless the person picked [GOOGLE_TTS]. */
    val ttsEngine: StateFlow<String> = _ttsEngine.asStateFlow()

    private val _sttEngine = MutableStateFlow(STT_ANDROID)
    /** [STT_ANDROID] unless the person picked [STT_WHISPER]. */
    val sttEngine: StateFlow<String> = _sttEngine.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var appCtx: Context? = null
    private var collector: Job? = null
    private var pending: Job? = null

    // Text to speech: created lazily on the main thread; [ttsReady] once its init succeeded.
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsFailed = false
    /** Which TextToSpeech an init answer is for: one replaced meanwhile (another engine picked) is ignored. */
    private var ttsGen = 0
    /** What to read once the engine finishes starting. */
    private var waiting: List<String> = emptyList()
    @Volatile private var lastUtterance = ""

    // Speech recognition: a new recognizer for each listen.
    private var recognizer: SpeechRecognizer? = null
    /** The person stopped this listen: what the recognizer says after that is not passed on. */
    private var cancelled = false
    // DarkProof voice: which listen is current; a recognizer's callbacks count only while its own session is.
    private var listenSession = 0
    private var listenJob: Job? = null

    // The reply already read (never twice) and the turn the person stopped (never read).
    private var lastSpokenId: String? = null
    private var skipTurn = false

    /** Idempotent: keeps the application context, loads the switch, and follows the chat once. */
    fun init(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        _enabled.value = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)
        loadEngines(app)
        if (collector?.isActive == true) return
        collector = scope.launch {
            var first = true
            var prevRunning = false
            var prevId: String? = null
            Chat.state.collect { s ->
                val id = s.open?.id
                val running = s.running
                if (first) {
                    first = false
                } else if (id != prevId) {
                    // Another conversation, a new chat, an old one opened: nothing is read.
                    pending?.cancel()
                    stopSpeaking()
                    skipTurn = false
                } else if (prevRunning && !running && id != null) {
                    if (skipTurn) {
                        skipTurn = false
                    } else if (_enabled.value) {
                        pending?.cancel()
                        pending = scope.launch { speakReplyOf(id) }
                    }
                }
                prevRunning = running
                prevId = id
            }
        }
    }

    /** The finished reply of conversation [id], read once it has settled. */
    private suspend fun speakReplyOf(id: String) {
        delay(SETTLE_MS)
        val s = Chat.state.value
        if (s.running || s.sending || s.open?.id != id || !_enabled.value) return
        val lastUser = s.items.indexOfLast { it.kind == ChatItem.KIND_USER }
        val item = s.items.drop(lastUser + 1)
            .lastOrNull { it.kind == ChatItem.KIND_ASSISTANT && it.text.isNotBlank() && !it.streaming }
        // DarkProof voice: nothing (new) to read still ends the turn, for call mode.
        if (item == null || item.id == lastSpokenId) {
            turnDone()
            return
        }
        lastSpokenId = item.id
        speak(speakable(item.text))
    }

    /** The switch: persisted; off stops the voice at once, on starts the engine so a missing one is said now. */
    fun setEnabled(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        if (appCtx == null) appCtx = app
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
        _enabled.value = on
        if (on) {
            ttsFailed = false
            ensureTts()
        } else {
            stopSpeaking()
        }
    }

    private fun loadEngines(app: Context) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _ttsEngine.value = p.getString(KEY_TTS, SHERPA_ENGINE).takeIf { it == GOOGLE_TTS } ?: SHERPA_ENGINE
        _sttEngine.value = p.getString(KEY_STT, STT_ANDROID).takeIf { it == STT_WHISPER } ?: STT_ANDROID
    }

    /** The reply's voice: persisted; the engine is started again with the new one (a missing one is said now). */
    fun setTtsEngine(ctx: Context, engine: String) {
        val app = ctx.applicationContext
        if (appCtx == null) appCtx = app
        val pick = if (engine == GOOGLE_TTS) GOOGLE_TTS else SHERPA_ENGINE
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TTS, pick).apply()
        if (pick == _ttsEngine.value) return
        _ttsEngine.value = pick
        stopSpeaking()
        releaseTts()
        ttsFailed = false
        if (_enabled.value) ensureTts()
    }

    /** The words heard: persisted, used from the next tap of the microphone. */
    fun setSttEngine(ctx: Context, engine: String) {
        val pick = if (engine == STT_WHISPER) STT_WHISPER else STT_ANDROID
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_STT, pick).apply()
        _sttEngine.value = pick
    }

    /** The name a person knows an engine by. */
    fun ttsName(engine: String): String = if (engine == GOOGLE_TTS) "Google Speech" else "SherpaTTS"

    private fun releaseTts() {
        ttsGen++
        tts?.let {
            runCatching { it.stop() }
            runCatching { it.shutdown() }
        }
        tts = null
        ttsReady = false
    }

    /** The person pressed Stop: silence now, and the cut-off reply of this turn is not read. */
    fun onUserStopped() {
        skipTurn = true
        pending?.cancel()
        stopSpeaking()
        // DarkProof voice: Stop ends a call too.
        Call.hangUp()
    }

    private fun ensureTts() {
        val ctx = appCtx ?: return
        if (tts != null || ttsFailed) return
        ttsReady = false
        // The chosen engine by name, not the default engine; no setLanguage()/setVoice(): the engine keeps
        // the voice/model the person selected in its own app.
        val engine = _ttsEngine.value
        val gen = ++ttsGen
        val created = TextToSpeech(ctx, { status -> if (gen == ttsGen) onTtsInit(ctx, status, engine) }, engine)
        // A missing engine may fail its init before the constructor returns.
        if (ttsFailed) {
            runCatching { created.shutdown() }
            return
        }
        created.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { _speaking.value = true }
            // DarkProof voice: the last chunk read (or failed) ends the turn, for call mode.
            override fun onDone(utteranceId: String?) { if (utteranceId == lastUtterance) { _speaking.value = false; turnDone() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { if (utteranceId == lastUtterance) { _speaking.value = false; turnDone() } }
            override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == lastUtterance) { _speaking.value = false; turnDone() } }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { _speaking.value = false }
        })
        tts = created
    }

    private fun onTtsInit(ctx: Context, status: Int, engine: String) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            val queued = waiting
            waiting = emptyList()
            if (queued.isNotEmpty() && _enabled.value) speak(queued)
        } else {
            // No fallback to another engine: the voice stays silent and the rest of the app is unaffected.
            ttsReady = false
            ttsFailed = true
            waiting = emptyList()
            tts?.let { runCatching { it.shutdown() } }
            tts = null
            Toast.makeText(ctx, "${ttsName(engine)} is not installed or not enabled. Install it and pick a voice there.", Toast.LENGTH_LONG).show()
            // DarkProof voice: a call cannot go on without a voice.
            turnDone("${ttsName(engine)} is not installed or not enabled.")
        }
    }

    /** Reads [chunks]: the first replaces whatever is being read, the rest follow it. */
    private fun speak(chunks: List<String>) {
        // DarkProof voice: call mode hears of a turn with nothing to read, or no voice to read it.
        if (chunks.isEmpty()) { turnDone(); return }
        if (ttsFailed) { turnDone("${ttsName(_ttsEngine.value)} is not installed or not enabled."); return }
        val t = tts
        if (t == null || !ttsReady) {
            waiting = chunks
            ensureTts()
            return
        }
        t.stop()
        val stamp = System.currentTimeMillis()
        chunks.forEachIndexed { i, chunk ->
            val id = "darkproof-$stamp-$i"
            if (i == chunks.lastIndex) lastUtterance = id
            t.speak(chunk, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    /** Silence now, and the queue cleared. */
    fun stopSpeaking() {
        waiting = emptyList()
        tts?.stop()
        _speaking.value = false
    }

    /**
     * Listens once and hands the words over: [onText] with what was heard (never blank), [onProblem]
     * with a short reason when something really went wrong. The voice stops first: the phone must
     * not hear itself. Main thread.
     */
    fun startListening(
        ctx: Context,
        onText: (String) -> Unit,
        onProblem: (String) -> Unit,
        onNothing: () -> Unit = {},
        // DarkProof voice: call mode hears a passing error (the service busy or disconnected) by its code, to try again.
        onTransient: ((Int) -> Unit)? = null,
        // DarkProof voice: the Whisper pop-up was closed without words (else this falls back to [onNothing]).
        onDismissed: (() -> Unit)? = null,
    ) {
        stopSpeaking()
        val whisper = _sttEngine.value == STT_WHISPER
        // Whisper: its own RecognitionService, by component, never the phone's default in its place.
        val whisperService = if (whisper) whisperService(ctx) else null
        if (whisper && whisperService == null) {
            Toast.makeText(ctx, "Whisper is not installed. Get it from F-Droid (org.woheller69.whisper) and open it once to fetch its model.", Toast.LENGTH_LONG).show()
            // DarkProof voice: said in the composer too, so a call ends with the reason.
            onProblem("Whisper is not installed.")
            return
        }
        // DarkProof voice: Whisper without its own microphone permission is said before it is asked.
        if (whisper && ctx.packageManager.checkPermission(Manifest.permission.RECORD_AUDIO, WHISPER_PACKAGE) != PackageManager.PERMISSION_GRANTED) {
            onProblem("Whisper has no microphone permission. Open the Whisper app, allow the mic, and download a model there.")
            return
        }
        if (!whisper && !SpeechRecognizer.isRecognitionAvailable(ctx)) {
            onProblem("No speech recognition service is available on this phone.")
            return
        }
        // DarkProof voice: Whisper listens in its own pop-up (its recognize screen, on top of this one):
        // a background service may not use the microphone under Android's while-in-use rule. Android's
        // own recognizer keeps the in-app path below.
        if (whisper) {
            val launch = whisperLaunch
            if (launch == null) {
                onProblem("Whisper opens over the chat: open the chat screen first.")
                return
            }
            releaseRecognizer()
            cancelled = false
            val session = ++listenSession
            popup = Popup(session, onText, onNothing, onDismissed ?: onNothing)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .setComponent(ComponentName(WHISPER_PACKAGE, WHISPER_ACTIVITY))
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            _listening.value = true
            try {
                launch(intent)
            } catch (e: ActivityNotFoundException) {
                popup = null
                _listening.value = false
                Toast.makeText(ctx, "Whisper is not installed. Get it from F-Droid (org.woheller69.whisper) and open it once to fetch its model.", Toast.LENGTH_LONG).show()
                onProblem("Whisper is not installed.")
            }
            return
        }
        // DarkProof voice: the previous recognizer is destroyed for good, and a new one is made only
        // after a short settle, so the service it let go of is free before it is asked again. A
        // listen, stop or destroy meanwhile moves [listenSession] on, and a stale one does nothing.
        releaseRecognizer()
        cancelled = false
        val session = ++listenSession
        _listening.value = true
        listenJob = scope.launch {
            delay(RECOGNIZER_SETTLE_MS)
            if (session != listenSession || cancelled) return@launch
            startRecognizer(ctx, session, whisper, whisperService, onText, onProblem, onNothing, onTransient)
        }
    }

    // DarkProof voice: the Whisper pop-up. ChatScreen registers the launcher; its result comes back to [whisperResult].
    internal class Popup(val session: Int, val onText: (String) -> Unit, val onNothing: () -> Unit, val onDismissed: () -> Unit)
    private var popup: Popup? = null
    /** Set by the composer while it is on screen: starts an activity for a result. */
    var whisperLaunch: ((Intent) -> Unit)? = null

    /**
     * The pop-up closed: RESULT_OK with words goes the way a recognizer's result does; RESULT_OK without,
     * nothing heard; anything else (Back, Cancel, the model download opening) it was dismissed. A result
     * after the listen was stopped (hang-up, another listen) is ignored.
     */
    fun whisperResult(code: Int, data: Intent?) {
        val p = popup ?: return
        popup = null
        if (p.session != listenSession || cancelled) return
        _listening.value = false
        val text = if (code == Activity.RESULT_OK) data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() else null
        when {
            !text.isNullOrBlank() -> p.onText(text)
            code == Activity.RESULT_OK -> p.onNothing()
            else -> p.onDismissed()
        }
    }

    /** Makes a fresh recognizer for listen [session] and starts it. */
    private fun startRecognizer(
        ctx: Context,
        session: Int,
        whisper: Boolean,
        whisperService: ComponentName?,
        onText: (String) -> Unit,
        onProblem: (String) -> Unit,
        onNothing: () -> Unit,
        onTransient: ((Int) -> Unit)?,
    ) {
        val r = if (whisperService != null) SpeechRecognizer.createSpeechRecognizer(ctx, whisperService) else SpeechRecognizer.createSpeechRecognizer(ctx)
        recognizer = r
        fun stale() = session != listenSession || recognizer !== r || cancelled
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { if (!stale()) _listening.value = false }
            override fun onError(error: Int) {
                // A recognizer cancelled, destroyed or replaced meanwhile says nothing.
                if (stale()) return
                _listening.value = false
                // DarkProof voice: the listen is over; its recognizer goes, so the next one starts clean.
                releaseRecognizer()
                // DarkProof voice: silence is not an error; call mode counts it ([onNothing]).
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) { onNothing(); return }
                // DarkProof voice: a passing error, for call mode to try again.
                if (onTransient != null && isTransient(error)) { onTransient(error); return }
                onProblem(
                    // DarkProof voice: Whisper's own refusal (its permission, or Android letting it hear only while its screen is open) is not ours.
                    if (whisper && error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) "Whisper refused the microphone (9). Open the Whisper app, allow the mic, and download a model there."
                    else if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) "Microphone permission is required for voice input."
                    // Whisper answers this while it has no model on the phone yet.
                    else if (whisper && error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) "Whisper has no model yet: open the Whisper app once to fetch one."
                    else recognitionProblem(error),
                )
            }
            override fun onResults(results: Bundle?) {
                if (stale()) return
                _listening.value = false
                // DarkProof voice: the listen is over; its recognizer goes, so the next one starts clean.
                releaseRecognizer()
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!text.isNullOrBlank()) onText(text) else onNothing()
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            // A hint: the phone's on-device recognizer where it has one.
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        _listening.value = true
        r.startListening(intent)
    }

    /** The Whisper app's RecognitionService, or null when the app is not installed. */
    private fun whisperService(ctx: Context): ComponentName? {
        val intent = Intent(RecognitionService.SERVICE_INTERFACE).setPackage(WHISPER_PACKAGE)
        val found = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.packageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            ctx.packageManager.queryIntentServices(intent, 0)
        }
        val info = found.firstOrNull()?.serviceInfo ?: return null
        return ComponentName(info.packageName, info.name)
    }

    /** Stops listening without handing anything over. Main thread. */
    fun stopListening() {
        cancelled = true
        listenSession++
        listenJob?.cancel()
        listenJob = null
        _listening.value = false
        // DarkProof voice: destroyed, not only cancelled, so nothing of it is left for the next listen.
        releaseRecognizer()
    }

    /** DarkProof voice: the current recognizer cancelled and destroyed, and a listen still settling called off. */
    private fun releaseRecognizer() {
        // DarkProof voice: a Whisper pop-up still open has no listen to answer to any more.
        popup = null
        listenSession++
        listenJob?.cancel()
        listenJob = null
        recognizer?.let {
            runCatching { it.cancel() }
            runCatching { it.destroy() }
        }
        recognizer = null
    }

    /** The Activity is going: recognizer and engine released, the chat no longer followed. A later [init] starts again. */
    fun shutdown() {
        // DarkProof voice: a call ends with the Activity.
        Call.hangUp()
        _listening.value = false
        releaseRecognizer()
        pending?.cancel()
        pending = null
        waiting = emptyList()
        releaseTts()
        _speaking.value = false
        collector?.cancel()
        collector = null
    }
}

/** Under TextToSpeech.getMaxSpeechInputLength() (4000 on current Android), with room to spare. */
private const val SPEAK_CAP = 3500

private val FENCE = Regex("(?m)^\\s*(```|~~~)[^\\n]*$")
private val IMAGE_OR_LINK = Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)")
private val BARE_URL = Regex("(?i)\\b(?:https?://|www\\.)\\S+")
private val HEADING = Regex("(?m)^\\s{0,3}#{1,6}\\s*")
private val QUOTE = Regex("(?m)^\\s*(?:>\\s?)+")
private val EMPHASIS = Regex("[*_]+")
private val SPACE = Regex("\\s+")
private val SENTENCE_END = Regex("(?<=[.!?])\\s+")

/**
 * A reply's Markdown as text to read aloud, in chunks each shorter than [SPEAK_CAP]: fences and
 * code ticks, heading, emphasis and quote marks gone, a link read as its label, a bare URL dropped,
 * whitespace collapsed, split at sentence ends.
 */
internal fun speakable(markdown: String): List<String> {
    val plain = markdown
        .replace(FENCE, " ")
        .replace("`", "")
        .replace(IMAGE_OR_LINK, "$1")
        .replace(BARE_URL, " ")
        .replace(HEADING, "")
        .replace(QUOTE, "")
        .replace(EMPHASIS, "")
        .replace(SPACE, " ")
        .trim()
    if (plain.isEmpty()) return emptyList()
    val chunks = mutableListOf<String>()
    val current = StringBuilder()
    fun flush() {
        if (current.isNotBlank()) chunks += current.toString().trim()
        current.setLength(0)
    }
    for (sentence in plain.split(SENTENCE_END)) {
        var rest = sentence.trim()
        if (rest.isEmpty()) continue
        // A sentence longer than the cap on its own is cut at a space (or hard) before it.
        while (rest.length >= SPEAK_CAP) {
            flush()
            val cut = rest.lastIndexOf(' ', SPEAK_CAP - 1).takeIf { it > 0 } ?: (SPEAK_CAP - 1)
            chunks += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isEmpty()) continue
        if (current.isNotEmpty() && current.length + 1 + rest.length >= SPEAK_CAP) flush()
        if (current.isNotEmpty()) current.append(' ')
        current.append(rest)
    }
    flush()
    return chunks.filter { it.isNotBlank() }
}

/** DarkProof voice: a recognizer error that often passes on its own: the service busy, failing or disconnected. */
internal fun isTransient(error: Int): Boolean = error == SpeechRecognizer.ERROR_SERVER ||
    error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        (error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS || error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED))

/** DarkProof voice: a recognizer error in a few words, its code kept for debugging. */
internal fun recognitionProblem(error: Int): String = when (error) {
    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition: the network timed out (1)."
    SpeechRecognizer.ERROR_NETWORK -> "Speech recognition needs the network, and it failed (2)."
    SpeechRecognizer.ERROR_AUDIO -> "The microphone could not be recorded (3)."
    SpeechRecognizer.ERROR_SERVER -> "The speech service failed (4)."
    SpeechRecognizer.ERROR_CLIENT -> "Speech recognition stopped unexpectedly (5)."
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The speech service is busy (8)."
    else -> when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "Too many speech requests; wait a moment (10)."
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "The speech service disconnected (11)."
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "The speech service does not support this language (12)."
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "The speech service has no language data for this (13)."
        else -> "Speech recognition error ($error)."
    }
}
