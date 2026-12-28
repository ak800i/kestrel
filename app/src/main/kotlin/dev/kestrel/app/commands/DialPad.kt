package dev.kestrel.app.commands

import dev.kestrel.commands.phone.PhoneNumbers
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import dev.kestrel.safety.EmergencyGuard as SafetyGuard

/**
 * One element of a dial pad with the app's live view behind it: two are equal when they are the same view, whatever it shows.
 * Every read and action asks the app itself, which blocks for up to 5 s, and a "stop" does not interrupt it.
 */
internal interface DialPart {
    val element: ScreenElement

    /** The exact text that the app shows here now, empty for none, or null when Kestrel cannot read it. */
    fun read(): String?

    /** Whether the app shows it now as a button that can be pressed. */
    fun ready(): Boolean

    fun click(): Boolean

    fun longClick(): Boolean

    /** Empties this field, while it shows exactly [held], by its own set-text action; false when it does not show that it did. */
    suspend fun clear(held: String): Boolean
}

/** What [DialPad.of] finds: the [DialPad], or why Kestrel presses nothing. */
internal sealed interface FoundPad

/** No dial pad that is identified without doubt. */
internal data object NoPad : FoundPad

/** More than one button could be Call, such as one of a call-history row, which calls someone else. */
internal data object SeveralCallButtons : FoundPad

/**
 * The dial pad of a phone app, identified as a whole ([of]): one window with its [call] button, the [field] that holds the
 * number which that button calls, and its [deleteKey], if any. [others] are the app's other text fields, such as a search
 * field. Kestrel acts only on these parts, and only after [look] has found the same dial pad again.
 */
internal data class DialPad(val call: DialPart, val field: DialPart, val deleteKey: DialPart?, val others: List<DialPart>) : FoundPad {
    private data class Shown(val number: String, val others: List<String>)

    /**
     * What the fields show, right before an action on [part]: null when [find] no longer gives this dial pad, when [part]
     * cannot be pressed, or when a field cannot be read. The action takes whatever [field] holds then, so [field] is read last.
     */
    private suspend fun look(find: suspend () -> FoundPad, part: DialPart? = null): Shown? {
        if (find() != this || part?.ready() == false) return null
        val around = others.map { it.read() ?: return null }
        val number = field.read() ?: return null
        currentCoroutineContext().ensureActive()
        return Shown(number, around)
    }

    /**
     * Presses Call only while [field] shows exactly [digits], the number that Kestrel announced, and no other field shows
     * another number: one that differs only in its "+", "*", "#", pause or wait is another one, while the phone app's spaces
     * and dashes may differ. Null once the press went through; otherwise how it ended.
     */
    suspend fun press(digits: String, find: suspend () -> FoundPad): Pressed? {
        val shown = look(find, call) ?: return Pressed.REFUSED
        fun another(text: String) = PhoneNumbers.dialable(text) != digits
        return when {
            shown.number.isBlank() -> Pressed.REFUSED
            another(shown.number) -> Pressed.OTHER_NUMBER
            others.zip(shown.others).any { (other, text) -> SafetyGuard.showsNumber(other.element, text) && another(text) } -> Pressed.OTHER_NUMBER
            call.click() -> null
            else -> Pressed.REFUSED
        }
    }

    /**
     * Empties [field] while it shows [digits], before a DIAL with [digits] (the controller's decision on Task 6's review):
     * Google's phone app keeps its own number empty after a DIAL with the number that its field already shows, and its call
     * button then calls no one. Kestrel tries the field's own set-text action; then a long press on the delete key,
     * which empties Google's field; and only when the app refuses that one, single presses. Each step needs every field exactly
     * as the step before left it, and each single press must take exactly the last character; anything else ends it.
     */
    suspend fun empty(digits: String, find: suspend () -> FoundPad) {
        var held = look(find) ?: return
        if (PhoneNumbers.dialable(held.number) != digits || field.clear(held.number)) return
        val key = deleteKey ?: return
        if (look(find, key) != held) return
        if (key.longClick()) {
            firstChange(held.number)
            return
        }
        while (held.number.isNotEmpty() && look(find, key) == held && key.click()) {
            val left = held.number.dropLast(1)
            if (firstChange(held.number) != left) return
            held = held.copy(number = left)
        }
    }

    // The first text other than [before] that [field] shows, or null when it cannot be read or shows none in time.
    private suspend fun firstChange(before: String): String? = withTimeoutOrNull(CHANGE_MILLIS) {
        var now = field.read()
        while (now == before) {
            delay(POLL_MILLIS)
            now = field.read()
        }
        now
    }

    companion object {
        private const val GOOGLE_CALL_BUTTON = ":id/dialpad_voice_call_button"
        private val CALL_NAMES = setOf("call", "dial", "voice call")
        private const val CHANGE_MILLIS = 1_000L
        private const val POLL_MILLIS = 100L

        /**
         * The dial pad of [phoneApp] in [snapshot] (design D11). The app must show exactly one field for the number, by the view
         * ID `digits`, or when none has it, by an input type for phone numbers. That field's window must have exactly one Call
         * button, Google's by its view ID, or when none has it, by the name "Call", "Dial" or "Voice call", and at most one
         * delete key. Each count takes every candidate, also one that is disabled, takes no touch or is not editable, so that
         * another element is never left as the only one.
         */
        fun of(snapshot: ScreenSnapshot, phoneApp: String, part: (ScreenElement) -> DialPart): FoundPad {
            val own = snapshot.elements.filter { it.packageName == phoneApp }
            val field = own.filter(SafetyGuard::isDigits).ifEmpty { own.filter { it.phone } }.singleOrNull() ?: return NoPad
            val window = own.filter { it.windowId == field.windowId }
            val calls = window.filter { it.viewId?.endsWith(GOOGLE_CALL_BUTTON) == true }
                .ifEmpty { window.filter { AndroidDialer.namesOf(snapshot, it).any(CALL_NAMES::contains) } }
                .let { buttons(snapshot, it) }
            val deleteKeys = buttons(snapshot, window.filter(SafetyGuard::isNamedDelete))
            return when {
                calls.size > 1 -> SeveralCallButtons
                calls.isEmpty() || deleteKeys.size > 1 -> NoPad
                else -> DialPad(
                    part(calls.single()),
                    part(field),
                    deleteKeys.singleOrNull()?.let(part),
                    own.filter { it != field && SafetyGuard.isNumberField(it) }.map(part),
                )
            }
        }

        // The buttons among [found]: a text or an icon inside one of them, which cannot be pressed on its own, is that same
        // button. Anything else counts, also a disabled button, which may take no touch just now.
        private fun buttons(snapshot: ScreenSnapshot, found: List<ScreenElement>): List<ScreenElement> = found.filterNot { element ->
            element.enabled && !pressable(element) &&
                generateSequence(element.parent) { snapshot.elements[it].parent }.map(snapshot.elements::get).any { it in found && pressable(it) }
        }

        private fun pressable(element: ScreenElement) = element.clickable || element.longClickable || element.actions.isNotEmpty()
    }
}
