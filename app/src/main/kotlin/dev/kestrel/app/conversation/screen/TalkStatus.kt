package dev.kestrel.app.conversation.screen

import dev.kestrel.app.listen.CalledNames
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.orchestrator.State
import dev.kestrel.app.orchestrator.Work
import dev.kestrel.safety.SafetySettings
import dev.kestrel.app.orchestrator.Mode as ListeningMode
import dev.kestrel.safety.Mode as SafetyMode

/** Whether Kestrel listens, as the conversation screen says it (spec 22.2). */
internal enum class ListeningLine { OFF, STARTING, LISTENING, PAUSED, CALL }

/** What the conversation screen's Speak button is doing: nothing, loading Kestrel's speech engines, or taking the words. */
internal enum class SpeakState { READY, STARTING, LISTENING }

/**
 * The conversation screen's status (spec 22.2): whether Kestrel listens, what its Speak button does now, and the safety
 * mode and test mode that a task given there runs in ([safety]; null until they have been read). [name] is what Kestrel
 * listens for: "Kestrel", or the name that the owner gave it.
 */
internal data class TalkStatus(
    val listening: ListeningLine = ListeningLine.OFF,
    val speak: SpeakState = SpeakState.READY,
    val safety: SafetyMode? = null,
    val testMode: Boolean = false,
    val name: String = CalledNames.KESTREL,
) {
    // The name may be the owner's own (spec 13.5).
    override fun toString() = "TalkStatus($listening, $speak, safety=$safety, testMode=$testMode)"

    companion object {
        fun of(state: State, phase: SessionPhase, safety: SafetySettings?, names: CalledNames = CalledNames()): TalkStatus {
            val loading = state.mode != ListeningMode.OFF && phase != SessionPhase.READY
            return TalkStatus(
                listening = when (state.mode) {
                    ListeningMode.OFF -> ListeningLine.OFF
                    ListeningMode.LISTENING -> if (loading) ListeningLine.STARTING else ListeningLine.LISTENING
                    ListeningMode.PAUSED -> ListeningLine.PAUSED
                    ListeningMode.RINGING, ListeningMode.IN_CALL -> ListeningLine.CALL
                },
                speak = when {
                    loading -> SpeakState.STARTING
                    state.work == Work.AWAITING_TASK -> SpeakState.LISTENING
                    else -> SpeakState.READY
                },
                safety = safety?.mode,
                testMode = safety?.testMode == true,
                name = names.shown,
            )
        }
    }
}
