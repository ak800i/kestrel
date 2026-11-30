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
        val NONE = InputFocus()
    }
}

/**
 * What the Rules read as the Orchestrator handles an event, without a binder call and without keeping a copy of the
 * executor's state (design spec, sections 9.5 and 22.7.2): whether dictation would type the words that it gets into the
 * focused field ([dictates], the routing's rule of section 9.5), and what has the focus ([focus]), both from the newest
 * snapshot; and the time in milliseconds on a monotonic clock ([now]), which the offer's deadline and its timer share.
 * Each is read only where a rule needs it.
 */
class EventReading(
    val dictates: (String) -> Boolean = { false },
    val focus: () -> InputFocus = { InputFocus.NONE },
    val now: () -> Long = { 0L },
) {
    companion object {
        val NONE = EventReading()
    }
}
