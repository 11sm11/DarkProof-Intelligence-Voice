package io.bigmoeonedge.app.voice

/**
 * DarkProof voice: call mode's turns, without Android: the person speaks, the reply is written and
 * read aloud, the person speaks again. What each event asks for is a [Step]: listen (after the
 * "your turn" beep), send what was heard (after the "got it" beep), or end the call.
 * A turn with nothing heard listens again; [maxQuiet] of them in a row end the call.
 */
internal class CallTurns(private val maxQuiet: Int = 3, private val maxRetries: Int = 2) {
    enum class Phase { IDLE, LISTENING, WAITING }

    sealed interface Step {
        // DarkProof voice: a passing recognizer error: listen again for the same turn, without a beep.
        data object Retry : Step
        /** Nothing to do: an event out of turn (late, or after the call ended). */
        data object None : Step
        data object Listen : Step
        data class Send(val text: String) : Step
        /** [reason] for the composer's line, or null when the person hung up. */
        data class End(val reason: String?) : Step
    }

    var phase = Phase.IDLE
        private set
    var quiet = 0
        private set
    /** Passing errors tried again in this turn. */
    var retries = 0
        private set
    /** DarkProof voice: Whisper pop-ups closed without words, in a row. */
    var dismissals = 0
        private set

    fun start(): Step {
        if (phase != Phase.IDLE) return Step.None
        quiet = 0
        retries = 0
        dismissals = 0
        phase = Phase.LISTENING
        return Step.Listen
    }

    fun heard(text: String): Step {
        if (phase != Phase.LISTENING) return Step.None
        if (text.isBlank()) return nothing()
        quiet = 0
        retries = 0
        dismissals = 0
        phase = Phase.WAITING
        return Step.Send(text.trim())
    }

    fun nothing(): Step {
        if (phase != Phase.LISTENING) return Step.None
        retries = 0
        quiet++
        if (quiet >= maxQuiet) return end(QUIET_END)
        return Step.Listen
    }

    /** The reply was written and read to its end. */
    fun replied(): Step {
        if (phase != Phase.WAITING) return Step.None
        phase = Phase.LISTENING
        return Step.Listen
    }

    /** A passing recognizer error: up to [maxRetries] tries again, then counted as a turn with nothing heard. */
    fun transient(): Step {
        if (phase != Phase.LISTENING) return Step.None
        retries++
        if (retries <= maxRetries) return Step.Retry
        retries = 0
        return nothing()
    }

    /** The Whisper pop-up was closed without words: a quiet turn, and the second one in a row ends the call. */
    fun dismissed(): Step {
        if (phase != Phase.LISTENING) return Step.None
        dismissals++
        if (dismissals >= MAX_DISMISSED) return end(DISMISSED_END)
        return nothing()
    }

    fun problem(reason: String): Step = if (phase == Phase.IDLE) Step.None else end(reason)

    fun hangUp(): Step = if (phase == Phase.IDLE) Step.None else end(null)

    private fun end(reason: String?): Step {
        phase = Phase.IDLE
        return Step.End(reason)
    }

    companion object {
        const val QUIET_END = "Call ended: nothing heard for three turns."
        const val DISMISSED_END = "Call ended: the Whisper pop-up was closed twice."
        const val MAX_DISMISSED = 2
    }
}
