package dev.kestrel.app.orchestrator

import dev.kestrel.safety.SensitiveKind

/**
 * What has the focus on the screen as the Orchestrator handles an event, from the screen layer's newest snapshot (design
 * spec, sections 9.7, 13.5 and 22.7.2): [privateInput], the kind of sensitive field or element that has the focus, or
 * null (Kestrel's one check `privateInput`); whether dictation is on for the focused field ([dictating]), also in a phone
 * number field; whether a text field has the focus while the keyboard shows ([typing]); and the app in front ([front]), by
 * its package, or null. Its text form never names the app.
 */
data class InputFocus(
    val privateInput: SensitiveKind? = null,
    val dictating: Boolean = false,
    val typing: Boolean = false,
    val front: String? = null,
) {
    override fun toString() = "InputFocus(privateInput=$privateInput, dictating=$dictating, typing=$typing, front=${front != null})"

    companion object {
        /** Nothing has the focus: no field, no sensitive element and no app in front. */
        val NONE = InputFocus()
    }
}

/**
 * Where the Orchestrator reads each event's [EventReading] from (design spec, sections 9.5 and 22.7.2), without a binder
 * call and without keeping a copy of the executor's state: whether dictation would type the words that it gets into the
 * focused field ([dictates], the routing's rule of section 9.5), and what has the focus ([focus]), both from the newest
 * snapshot, or null when what has the focus is unknown; and the time in milliseconds on a monotonic clock ([clock]),
 * which the offer's deadline and its timer share. They run on the Orchestrator's coroutine, so they must return quickly
 * and must not throw.
 */
class EventReader(
    private val dictates: (String) -> Boolean = { false },
    private val focus: () -> InputFocus? = { InputFocus.NONE },
    val clock: () -> Long = { 0L },
    private val speechPending: () -> Boolean = { false },
) {
    /** The reading of the event that the Orchestrator handles now. */
    fun read(): EventReading = EventReading(dictates, focus, clock, speechPending())

    companion object {
        val NONE = EventReader()
    }
}

/**
 * What the Rules read as the Orchestrator handles one event (design spec, sections 9.5 and 22.7.2): whether dictation
 * would type the words that it gets into the focused field ([dictates]); what has the focus ([focus]), or null when it
 * is unknown, because it could not be read, which each rule that reads it decides about itself; and the event's
 * time ([now]) on [EventReader.clock]'s clock. The focus and the time are each read at most once per event, the first
 * time that a rule needs them, so that every rule of one step sees the same focus and the same time, and a step that
 * needs neither reads neither.
 */
class EventReading(
    val dictates: (String) -> Boolean = { false },
    focus: () -> InputFocus? = { InputFocus.NONE },
    now: () -> Long = { 0L },
    val speechPending: Boolean = false,
) {
    val focus: InputFocus? by lazy(focus)
    val now: Long by lazy(now)

    companion object {
        val NONE = EventReading()
    }
}
