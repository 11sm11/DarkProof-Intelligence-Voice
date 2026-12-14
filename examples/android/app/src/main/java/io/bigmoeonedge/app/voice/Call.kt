package io.bigmoeonedge.app.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * DarkProof voice: call mode, hands-free turns with the model. A short rising beep says "your turn"
 * and the microphone opens (the engine picked in Settings > Input/Output Audio); what is heard gets a
 * lower double beep and goes the composer's own way (its Chat.send); the reply streams into the chat
 * as always and is read aloud, and only once its last chunk has been read does the next turn start.
 * The microphone is never open while the voice speaks. Replies are read for the call's length; the
 * voice switch goes back to where it was at hang-up. Main thread.
 */
object Call {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val turns = CallTurns()
    private var ctx: Context? = null
    private var send: ((String) -> Unit)? = null
    private var onProblem: ((String) -> Unit)? = null
    private var tone: ToneGenerator? = null
    private var voiceWasOn = false
    private var watch: Job? = null
    private var step: Job? = null
    /** The turn count when the words went: the reply's end is the next one. */
    private var sentAt = 0L
    /** The chat's error line when the words went: only a new one ends the call. */
    private var errorAtSend: String? = null

    /** Starts a call: [send] is the composer's send, [problem] its voice line. RECORD_AUDIO is already granted. */
    fun start(context: Context, send: (String) -> Unit, problem: (String) -> Unit) {
        if (_active.value) return
        ctx = context
        this.send = send
        onProblem = problem
        voiceWasOn = Voice.enabled.value
        if (!voiceWasOn) Voice.setEnabled(context, true)
        tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, TONE_VOLUME) }.getOrNull()
        _active.value = true
        watch = scope.launch {
            launch {
                Voice.turnEnd.collect { end ->
                    if (turns.phase != CallTurns.Phase.WAITING || end.seq <= sentAt) return@collect
                    val problem = end.problem ?: replyError()
                    act(if (problem != null) turns.problem(problem) else turns.replied())
                }
            }
            launch {
                var openId = Chat.state.value.open?.id
                Chat.state.collect { s ->
                    // The send was not taken, or another conversation was opened: the call ends.
                    if (turns.phase == CallTurns.Phase.WAITING && s.error != null && s.error != errorAtSend) act(turns.problem(s.error))
                    val id = s.open?.id
                    if (openId != null && id != openId) act(turns.hangUp())
                    if (id != null) openId = id
                }
            }
        }
        act(turns.start())
    }

    /** Ends the call, if one is on: the Hang-up button, Stop, leaving the chat. */
    fun hangUp() {
        act(turns.hangUp())
    }

    private fun act(next: CallTurns.Step) {
        when (next) {
            CallTurns.Step.None -> {}
            CallTurns.Step.Listen -> listen(beepFirst = true)
            // DarkProof voice: the same turn again after a passing recognizer error, quietly.
            CallTurns.Step.Retry -> listen(beepFirst = false)
            is CallTurns.Step.Send -> {
                sentAt = Voice.turnEnd.value.seq
                errorAtSend = Chat.state.value.error
                step?.cancel()
                step = scope.launch { beep(ToneGenerator.TONE_PROP_ACK, GOT_IT_MS) }
                send?.invoke(next.text)
            }
            is CallTurns.Step.End -> finish(next.reason)
        }
    }

    /** Listens for a turn: after the "your turn" beep, or at once (a retry). Voice makes a fresh recognizer after a settle. */
    private fun listen(beepFirst: Boolean) {
        step?.cancel()
        step = scope.launch {
            if (beepFirst) {
                // Never over the voice: wait for it to finish, then the beep, then the microphone.
                Voice.speaking.first { !it }
                beep(ToneGenerator.TONE_PROP_BEEP, YOUR_TURN_MS)
            } else {
                delay(RETRY_DELAY_MS)
            }
            val c = ctx ?: return@launch
            if (turns.phase != CallTurns.Phase.LISTENING) return@launch
            Voice.startListening(
                c,
                onText = { act(turns.heard(it)) },
                onProblem = { act(turns.problem(it)) },
                onNothing = { act(turns.nothing()) },
                // DarkProof voice: a passing error (busy, disconnected) is tried again, not an end.
                onTransient = { act(turns.transient()) },
                // DarkProof voice: the Whisper pop-up closed without words.
                onDismissed = { act(turns.dismissed()) },
            )
        }
    }

    /** An error notice in the reply: the call ends with it rather than talking past it. */
    private fun replyError(): String? {
        val items = Chat.state.value.items
        val lastUser = items.indexOfLast { it.kind == ChatItem.KIND_USER }
        return items.drop(lastUser + 1).lastOrNull { it.kind == ChatItem.KIND_NOTICE && it.level == "error" }
            ?.text?.takeIf { it.isNotBlank() }
    }

    private fun finish(reason: String?) {
        step?.cancel()
        step = null
        watch?.cancel()
        watch = null
        Voice.stopListening()
        Voice.stopSpeaking()
        val c = ctx
        if (!voiceWasOn && c != null) Voice.setEnabled(c, false)
        val problem = onProblem
        ctx = null
        send = null
        onProblem = null
        _active.value = false
        val t = tone
        tone = null
        if (t != null) {
            runCatching { t.startTone(ToneGenerator.TONE_PROP_NACK, END_MS) }
            scope.launch {
                delay(END_MS + TONE_TAIL_MS)
                runCatching { t.release() }
            }
        }
        if (reason != null) problem?.invoke(reason)
    }

    /** Plays a tone and waits it out, so the microphone does not hear it. */
    private suspend fun beep(kind: Int, ms: Int) {
        val t = tone ?: return
        runCatching { t.startTone(kind, ms) }
        delay(ms + TONE_TAIL_MS)
    }

    private const val TONE_VOLUME = 60
    private const val YOUR_TURN_MS = 150
    private const val GOT_IT_MS = 200
    private const val END_MS = 300
    private const val TONE_TAIL_MS = 120L
    private const val RETRY_DELAY_MS = 600L
}
