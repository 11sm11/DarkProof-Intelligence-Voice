package io.bigmoeonedge.app

import io.bigmoeonedge.app.voice.CallTurns
import io.bigmoeonedge.app.voice.CallTurns.Phase
import io.bigmoeonedge.app.voice.CallTurns.Step
import org.junit.Assert.assertEquals
import org.junit.Test

/** DarkProof voice: call mode's turns: listen, send, wait for the reply to be read, listen again. */
class CallTurnsTest {
    @Test
    fun aTurnGoesListenSendWaitListen() {
        val c = CallTurns()
        assertEquals(Step.Listen, c.start())
        assertEquals(Step.Send("hello there"), c.heard("  hello there "))
        assertEquals(Phase.WAITING, c.phase)
        // Nothing heard while the reply is on its way: never listened for, so ignored.
        assertEquals(Step.None, c.nothing())
        assertEquals(Step.None, c.heard("late"))
        assertEquals(Step.Listen, c.replied())
        assertEquals(Phase.LISTENING, c.phase)
    }

    @Test
    fun threeQuietTurnsEndTheCall() {
        val c = CallTurns()
        c.start()
        assertEquals(Step.Listen, c.nothing())
        assertEquals(Step.Listen, c.heard("   "))
        assertEquals(Step.End(CallTurns.QUIET_END), c.nothing())
        assertEquals(Phase.IDLE, c.phase)
    }

    @Test
    fun speakingResetsTheQuietCount() {
        val c = CallTurns()
        c.start()
        c.nothing(); c.nothing()
        c.heard("yes")
        c.replied()
        assertEquals(0, c.quiet)
        assertEquals(Step.Listen, c.nothing())
    }

    @Test
    fun problemsAndHangUpEndOnce() {
        val c = CallTurns()
        assertEquals(Step.None, c.hangUp())
        c.start()
        assertEquals(Step.End("Whisper is not installed."), c.problem("Whisper is not installed."))
        assertEquals(Step.None, c.hangUp())
        assertEquals(Step.None, c.replied())
        c.start()
        c.heard("hi")
        assertEquals(Step.End(null), c.hangUp())
        assertEquals(Step.Listen, c.start())
    }
    // DarkProof voice: a passing recognizer error (busy, disconnected) is tried again twice, then counts as a quiet turn.
    @Test
    fun transientErrorsRetryThenCountAsQuiet() {
        val c = CallTurns()
        c.start()
        assertEquals(Step.Retry, c.transient())
        assertEquals(Step.Retry, c.transient())
        assertEquals(Phase.LISTENING, c.phase)
        assertEquals(Step.Listen, c.transient())
        assertEquals(1, c.quiet)
        // A new turn may try again.
        assertEquals(Step.Retry, c.transient())
        c.heard("ok")
        assertEquals(Step.None, c.transient())
        c.replied()
        assertEquals(0, c.retries)
    }

    @Test
    fun transientErrorsCanEndAfterThreeQuietTurns() {
        val c = CallTurns()
        c.start()
        repeat(2) {
            c.transient(); c.transient()
            assertEquals(Step.Listen, c.transient())
        }
        c.transient(); c.transient()
        assertEquals(Step.End(CallTurns.QUIET_END), c.transient())
    }
    // DarkProof voice: closing the Whisper pop-up without words is a quiet turn; twice in a row ends the call.
    @Test
    fun twoClosedPopupsInARowEndTheCall() {
        val c = CallTurns()
        c.start()
        assertEquals(Step.Listen, c.dismissed())
        assertEquals(1, c.quiet)
        assertEquals(Step.End(CallTurns.DISMISSED_END), c.dismissed())
        assertEquals(Phase.IDLE, c.phase)
    }

    @Test
    fun aHeardTurnBetweenClosedPopupsStartsTheCountAgain() {
        val c = CallTurns()
        c.start()
        assertEquals(Step.Listen, c.dismissed())
        c.heard("hello")
        c.replied()
        assertEquals(0, c.dismissals)
        assertEquals(Step.Listen, c.dismissed())
        assertEquals(Step.None, CallTurns().dismissed())
    }
}
