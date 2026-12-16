package io.bigmoeonedge.app.voice

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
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
import io.bigmoeonedge.app.chat.ChatUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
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
    private const val KEY_STREAM = "stream_output"
    // DarkProof voice: the Bluetooth headset's microphone for speech input (default on), and whether its permission was asked once.
    private const val KEY_BT = "bt_mic"
    private const val KEY_BT_ASKED = "bt_asked"
    /** How long an older phone (below Android 12) waits for the headset's hands-free link before using the phone's mic. */
    private const val SCO_TIMEOUT_MS = 3000L
    /**
     * DarkProof voice: how long the recognizer waits in silence, after speech, before it ends the listen (10 s).
     * Sent as EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS; a recognizer service may ignore it.
     */
    private const val SILENCE_COMPLETE_MS = 10_000L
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

    private val _streamOutput = MutableStateFlow(true)
    /** DarkProof voice: read a reply aloud while it is still being written (sentence by sentence). Default on. */
    val streamOutput: StateFlow<Boolean> = _streamOutput.asStateFlow()

    private val _btMic = MutableStateFlow(true)
    /** DarkProof voice: listen through a connected Bluetooth headset's microphone, else the phone's. Default on. */
    val btMic: StateFlow<Boolean> = _btMic.asStateFlow()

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
    /** Whether the last of [waiting] ends the turn (false while a streamed reply is still being written). */
    private var waitingFinal = true
    /** DarkProof voice: Speak again: what waits for the engine was asked for by hand. */
    private var waitingAgain = false
    // DarkProof voice: Speak again: the utterance being read (or waiting) was asked for by hand, so it neither
    // needs replies read aloud to be on, nor ends a turn for call mode; [againId] its last chunk.
    private var againId = ""
    @Volatile private var lastUtterance = ""
    // DarkProof voice: streamed output. The last chunk queued while the reply was still being written, and whether it has been read.
    private val utterLock = Any()
    private var lastStreamId = ""
    private var streamPlayed = false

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

    // DarkProof voice: streamed output. How far into each reply item's raw text has been queued, for the current turn.
    private val streamSpoken = HashMap<String, Int>()
    /** Something of this turn has been queued while it streamed: the rest is added behind it, not flushed. */
    private var streamQueued = false
    /** The turn (its user item) the tracking above belongs to, and the turn the person silenced. */
    private var streamTurn: String? = null
    private var streamHalt: String? = null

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
                // DarkProof voice: streamed output, while a reply is being written (or has just finished).
                if (id != null && id == prevId && (running || prevRunning) && !skipTurn && _streamOutput.value && _enabled.value) streamPartial(s)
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
        // DarkProof voice: a reply already read while it streamed: only the unread tail is queued, and it ends the turn.
        val done = streamSpoken[item.id]
        if (done != null) {
            finishStreamed(item, done)
            return
        }
        speak(speakable(item.text), append = streamQueued)
    }

    /** The finished, streamed [item]: its tail from raw offset [from] is queued and ends the turn; no tail ends it behind what is queued. */
    private fun finishStreamed(item: ChatItem, from: Int) {
        val tail = speakable(item.text.substring(from.coerceIn(0, item.text.length)))
        if (tail.isNotEmpty()) {
            speak(tail, append = streamQueued)
            return
        }
        // Not ready yet: what waits for the engine is now the end of the turn.
        if (waiting.isNotEmpty()) {
            waitingFinal = true
            return
        }
        val now = synchronized(utterLock) {
            if (lastStreamId.isEmpty() || streamPlayed) true else { lastUtterance = lastStreamId; false }
        }
        if (now) turnDone()
    }

    /** DarkProof voice: the turn's tracking cleared. */
    private fun streamClear() {
        streamSpoken.clear()
        streamQueued = false
        synchronized(utterLock) { lastStreamId = ""; streamPlayed = false }
    }

    /**
     * DarkProof voice: streamed output. Queues what of the current turn's replies is complete enough to
     * read: the first chunk once about [STREAM_MIN_WORDS] words are in, then each finished sentence;
     * never inside an open code fence. A reply item already begun is queued to its end once it has finished.
     */
    private fun streamPartial(s: ChatUi) {
        if (ttsFailed) return
        val lastUser = s.items.indexOfLast { it.kind == ChatItem.KIND_USER }
        val turn = s.items.getOrNull(lastUser)?.id ?: ""
        if (turn == streamHalt) return
        if (turn != streamTurn) {
            streamClear()
            streamTurn = turn
        }
        for (item in s.items.drop(lastUser + 1)) {
            if (item.kind != ChatItem.KIND_ASSISTANT || item.text.isEmpty()) continue
            val pos = (streamSpoken[item.id] ?: if (item.streaming) 0 else continue).coerceAtMost(item.text.length)
            val cut = if (item.streaming) streamCut(item.text, pos, first = !streamQueued) else item.text.length
            if (cut <= pos) continue
            streamSpoken[item.id] = cut
            val chunks = speakable(item.text.substring(pos, cut))
            if (chunks.isEmpty()) continue
            speak(chunks, append = streamQueued, last = false)
            streamQueued = true
        }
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

    /** DarkProof voice: the stream switch, persisted; read from the next reply on. */
    fun setStreamOutput(ctx: Context, on: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_STREAM, on).apply()
        _streamOutput.value = on
    }

    /** DarkProof voice: the Bluetooth headset mic switch, persisted; off lets go of the headset at once. */
    fun setBtMic(ctx: Context, on: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BT, on).apply()
        _btMic.value = on
        if (!on) releaseBluetooth()
    }

    /** DarkProof voice: Android 12+ needs the Bluetooth permission before the headset can be used; true while it is still worth asking (once). */
    fun needsBtPermission(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return p.getBoolean(KEY_BT, true) && !btPermitted(ctx) && !p.getBoolean(KEY_BT_ASKED, false)
    }

    /** The Bluetooth permission has been asked: not asked again. */
    fun markBtAsked(ctx: Context) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BT_ASKED, true).apply()
    }

    private fun btPermitted(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    // DarkProof voice: Bluetooth headset mic. What is held while listening, so it can be let go of.
    private var btActive = false
    private var btToken = 0
    private var btSavedMode = AudioManager.MODE_NORMAL
    private var btAudio: AudioManager? = null

    private fun headsetInput(am: AudioManager): AudioDeviceInfo? =
        am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    /** A headset's microphone can be used now: the switch is on, the permission given, a headset connected, and no call going. */
    private fun btWanted(ctx: Context): Boolean = runCatching {
        if (!_btMic.value || !btPermitted(ctx)) return@runCatching false
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@runCatching false
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return@runCatching false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            headsetInput(am) != null
        } else {
            val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            am.isBluetoothScoAvailableOffCall && adapter != null &&
                adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
        }
    }.getOrDefault(false)

    /**
     * Makes a connected Bluetooth headset the microphone, and returns at once, without waiting for the
     * link, so listening starts with the beep. Anything that goes wrong (no headset, no permission,
     * refused, too slow) leaves the phone's microphone, as before; it never throws and never waits.
     */
    @Suppress("DEPRECATION")
    private suspend fun routeBluetooth(ctx: Context) {
        if (!btWanted(ctx)) return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        releaseBluetooth()
        val token = ++btToken
        try {
            btAudio = am
            btSavedMode = am.mode
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val device = headsetInput(am) ?: return
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                btActive = true
                if (!am.setCommunicationDevice(device)) { releaseBluetooth(); return }
            } else {
                val linked = CompletableDeferred<Boolean>()
                val rx = object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, i: Intent?) {
                        if (i?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED) linked.complete(true)
                    }
                }
                val app = ctx.applicationContext
                app.registerReceiver(rx, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
                try {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    btActive = true
                    am.startBluetoothSco()
                    am.isBluetoothScoOn = true
                } catch (e: Throwable) {
                    runCatching { app.unregisterReceiver(rx) }
                    throw e
                }
                // Not awaited: listening starts now. A background watcher gives up on a link that never comes.
                scope.launch {
                    try {
                        if (withTimeoutOrNull(SCO_TIMEOUT_MS) { linked.await() } != true && token == btToken) releaseBluetooth()
                    } finally {
                        runCatching { app.unregisterReceiver(rx) }
                    }
                }
            }
        } catch (e: CancellationException) {
            if (token == btToken) releaseBluetooth()
            throw e
        } catch (e: Throwable) {
            if (token == btToken) releaseBluetooth()
        }
    }

    /** Lets go of the headset microphone and puts the audio mode back, so replies are not left in call quality. Safe to call any time. */
    @Suppress("DEPRECATION")
    private fun releaseBluetooth() {
        btToken++
        if (!btActive) return
        btActive = false
        val am = btAudio ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                am.isBluetoothScoOn = false
                am.stopBluetoothSco()
            }
        }
        runCatching { am.mode = btSavedMode }
    }

    private fun loadEngines(app: Context) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _ttsEngine.value = p.getString(KEY_TTS, SHERPA_ENGINE).takeIf { it == GOOGLE_TTS } ?: SHERPA_ENGINE
        _sttEngine.value = p.getString(KEY_STT, STT_ANDROID).takeIf { it == STT_WHISPER } ?: STT_ANDROID
        _streamOutput.value = p.getBoolean(KEY_STREAM, true)
        _btMic.value = p.getBoolean(KEY_BT, true)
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
            override fun onDone(utteranceId: String?) { utteranceEnded(utteranceId) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { utteranceEnded(utteranceId) }
            override fun onError(utteranceId: String?, errorCode: Int) { utteranceEnded(utteranceId) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { _speaking.value = false }
        })
        tts = created
    }

    /** An utterance was read or failed: the last one of the turn ends it; the last streamed one is remembered as played. */
    private fun utteranceEnded(id: String?) {
        // DarkProof voice: Speak again ends by itself, without ending a turn for call mode.
        if (id != null && id == againId) {
            againId = ""
            _speaking.value = false
            return
        }
        val end = synchronized(utterLock) {
            if (id != null && id == lastStreamId) streamPlayed = true
            id == lastUtterance
        }
        if (end) { _speaking.value = false; turnDone() }
    }

    private fun onTtsInit(ctx: Context, status: Int, engine: String) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            val queued = waiting
            val fin = waitingFinal
            waiting = emptyList()
            waitingFinal = true
            val manual = waitingAgain
            waitingAgain = false
            if (queued.isNotEmpty() && (_enabled.value || manual)) {
                speak(queued, last = fin, manual = manual)
            }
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

    /**
     * Reads [chunks]: the first replaces whatever is being read, the rest follow it. DarkProof voice,
     * streamed output: [append] adds them all behind what is queued; [last] false means more of the
     * turn is still to come, so the last chunk does not end it.
     */
    private fun speak(chunks: List<String>, append: Boolean = false, last: Boolean = true, manual: Boolean = false) {
        // DarkProof voice: call mode hears of a turn with nothing to read, or no voice to read it.
        if (chunks.isEmpty()) { if (last && !manual) turnDone(); return }
        if (ttsFailed) {
            if (last && !manual) turnDone("${ttsName(_ttsEngine.value)} is not installed or not enabled.")
            return
        }
        val t = tts
        if (t == null || !ttsReady) {
            waiting = if (append) waiting + chunks else chunks
            waitingFinal = last
            waitingAgain = manual
            ensureTts()
            return
        }
        if (!append) t.stop()
        val stamp = System.currentTimeMillis()
        chunks.forEachIndexed { i, chunk ->
            val id = "darkproof-$stamp-$i"
            if (i == chunks.lastIndex) {
                if (manual) againId = id
                else if (last) lastUtterance = id else synchronized(utterLock) { lastStreamId = id; streamPlayed = false }
            }
            t.speak(chunk, if (i == 0 && !append) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    /**
     * DarkProof voice: Speak again, from an answer's speaker icon. Reads [markdown] aloud through the
     * chosen voice output, cleaned as a reply is ([speakable]), stopping anything being read now.
     * Works whether or not replies are read aloud on their own; a call in progress is left as it is.
     */
    fun speakAgain(ctx: Context, markdown: String) {
        if (appCtx == null) appCtx = ctx.applicationContext
        pending?.cancel()
        stopSpeaking()
        val chunks = speakable(markdown)
        if (chunks.isEmpty()) return
        ttsFailed = false
        speak(chunks, manual = true)
    }

    /** Silence now, and the queue cleared. */
    fun stopSpeaking() {
        waiting = emptyList()
        waitingAgain = false
        waitingFinal = true
        // DarkProof voice: streamed output: what was queued is gone, and this turn is not streamed again.
        streamHalt = Chat.state.value.let { st -> st.items.lastOrNull { it.kind == ChatItem.KIND_USER }?.id ?: "" }
        streamClear()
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
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_COMPLETE_MS)
            _listening.value = true
            fun open() {
                try {
                    launch(intent)
                } catch (e: ActivityNotFoundException) {
                    popup = null
                    releaseBluetooth()
                    _listening.value = false
                    Toast.makeText(ctx, "Whisper is not installed. Get it from F-Droid (org.woheller69.whisper) and open it once to fetch its model.", Toast.LENGTH_LONG).show()
                    onProblem("Whisper is not installed.")
                }
            }
            // DarkProof voice: a connected Bluetooth headset's mic first (a short wait); else the pop-up opens at once, as before.
            if (btWanted(ctx)) {
                listenJob = scope.launch {
                    routeBluetooth(ctx)
                    if (session != listenSession || cancelled) return@launch
                    open()
                }
            } else {
                open()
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
            // DarkProof voice: a connected Bluetooth headset's mic first; nothing changes when there is none.
            routeBluetooth(ctx)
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
        releaseBluetooth()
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
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_COMPLETE_MS)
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
        // DarkProof voice: the listen is over: the headset microphone is let go of and the audio mode restored.
        releaseBluetooth()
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
        waitingFinal = true
        streamClear()
        streamTurn = null
        streamHalt = null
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
private val CLAUSE_END = Regex("(?<=[.!?,;:])\\s+")

/** DarkProof voice: streamed output starts reading once about this many words are in. */
private const val STREAM_MIN_WORDS = 10

/**
 * DarkProof voice: streamed output. Of a reply still being written, [text], of which the first [from]
 * characters are already queued: the offset up to which more can be read now, or [from] when
 * nothing is ready. The first chunk of a turn ([first]) is cut at the first sentence or clause end
 * after [STREAM_MIN_WORDS] words; later ones take every finished sentence. Text inside a code fence
 * that is still open waits for its closing line; what comes before the fence is read.
 */
internal fun streamCut(text: String, from: Int, first: Boolean): Int {
    if (from >= text.length) return from
    val fences = FENCE.findAll(text).toList()
    val limit = if (fences.size % 2 == 1) fences.last().range.first else text.length
    if (limit <= from) return from
    val region = text.substring(from, limit)
    val cuts = (if (first) CLAUSE_END else SENTENCE_END).findAll(region).map { from + it.range.last + 1 }.toList()
    var best = if (first) {
        cuts.firstOrNull { SPACE.split(text.substring(from, it).trim()).size >= STREAM_MIN_WORDS } ?: from
    } else {
        cuts.lastOrNull() ?: from
    }
    // An open fence ends what comes before it, however short.
    if (limit < text.length && region.isNotBlank() && (best == from || !first)) best = limit
    return best
}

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
