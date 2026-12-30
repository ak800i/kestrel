package dev.kestrel.app.conversation.screen

import dev.kestrel.app.listen.CalledNames
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.orchestrator.State
import dev.kestrel.app.orchestrator.Work
import dev.kestrel.safety.SafetySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import dev.kestrel.app.orchestrator.Mode as ListeningMode
import dev.kestrel.safety.Mode as SafetyMode

/** What the conversation screen says about listening, its Speak button and the safety mode (spec 22.2). */
class TalkStatusTest {
    private fun of(mode: ListeningMode, phase: SessionPhase, work: Work = Work.IDLE) =
        TalkStatus.of(State(mode = mode, work = work), phase, null).let { it.listening to it.speak }

    @Test
    fun speakSaysThatKestrelStartsUntilItCanHearAndThenThatItListensForTheRequest() {
        assertEquals(ListeningLine.OFF to SpeakState.READY, of(ListeningMode.OFF, SessionPhase.CLOSED))
        assertEquals(ListeningLine.STARTING to SpeakState.STARTING, of(ListeningMode.LISTENING, SessionPhase.CLOSED))
        assertEquals(ListeningLine.STARTING to SpeakState.STARTING, of(ListeningMode.LISTENING, SessionPhase.LOADING))
        assertEquals(ListeningLine.LISTENING to SpeakState.LISTENING, of(ListeningMode.LISTENING, SessionPhase.READY, Work.AWAITING_TASK))
        assertEquals(ListeningLine.LISTENING to SpeakState.READY, of(ListeningMode.LISTENING, SessionPhase.READY))
        // A session that still closes after Off starts nothing.
        assertEquals(ListeningLine.OFF to SpeakState.READY, of(ListeningMode.OFF, SessionPhase.CLOSING))
    }

    @Test
    fun aPauseAndACallAreNoListening() {
        assertEquals(ListeningLine.PAUSED, of(ListeningMode.PAUSED, SessionPhase.READY).first)
        assertEquals(ListeningLine.CALL, of(ListeningMode.RINGING, SessionPhase.READY).first)
        assertEquals(ListeningLine.CALL, of(ListeningMode.IN_CALL, SessionPhase.READY).first)
    }

    @Test
    fun theSafetyModeIsTheStoredOneAndUnknownUntilItIsRead() {
        val read = TalkStatus.of(State(), SessionPhase.CLOSED, SafetySettings(testMode = false, mode = SafetyMode.FULL_AUTO))
        assertEquals(SafetyMode.FULL_AUTO to false, read.safety to read.testMode)
        assertEquals(null to false, TalkStatus.of(State(), SessionPhase.CLOSED, null).let { it.safety to it.testMode })
    }

    @Test
    fun itSaysWhatKestrelListensFor() {
        assertEquals("Kestrel", TalkStatus.of(State(), SessionPhase.CLOSED, null).name)
        val named = TalkStatus.of(State(), SessionPhase.CLOSED, null, CalledNames(own = "Tovari"))
        assertEquals("Tovari", named.name)
        assertFalse("$named", "Tovari" in "$named")
    }
}
