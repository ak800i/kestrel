package dev.kestrel.app.commands

import dev.kestrel.commands.phone.PhoneNumbers
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import dev.kestrel.safety.EmergencyGuard as SafetyGuard

/** The button of a phone app that calls the number of its dial pad, as [DialPad.callButton] finds it. */
internal sealed interface CallButton {
    class One(val element: ScreenElement) : CallButton

    /** No such button, or no dial pad whose button it could be. */
    data object None : CallButton

    /** More than one button could be it, such as one of a call-history row, which calls someone else. */
    data object Several : CallButton
}

/**
 * The one [field] of a phone app that holds the number which its Call and delete keys act on, and the app's [others], such as
 * a search field. A press acts on what [field] holds at that moment, so Kestrel reads it last, right before each press: a read
 * is a blocking binder call, which can wait for 5 s, and a "stop" does not interrupt it. Every `read` gives a field's text as
 * the app itself reports it now, empty for none, or null when Kestrel cannot read the field.
 */
internal class DialPad(val field: ScreenElement, private val others: List<ScreenElement>) {
    /**
     * Presses Call with [click] only while [field] shows exactly [digits], the number that Kestrel announced, and no other
     * field shows another number: it checks before the button says that it is [ready], and again right before the click. Null
     * once [click] went through; otherwise how the press ended.
     */
    suspend fun press(digits: String, read: suspend (ScreenElement) -> String?, ready: suspend () -> Boolean, click: suspend () -> Boolean): Pressed? {
        check(digits, read)?.let { return it }
        if (!ready()) return Pressed.REFUSED
        // The phone app may change the number until the click, as after another DIAL or the owner's typing.
        check(digits, read)?.let { return it }
        return if (click()) null else Pressed.REFUSED
    }

    /**
     * Null when the fields show [digits]; REFUSED when one could not be read or [field] is empty, because Kestrel cannot check
     * the number then; OTHER_NUMBER for any other number, also one that differs only in its "+", "*", "#", pause or wait, while
     * the phone app's spaces and dashes may differ.
     */
    private suspend fun check(digits: String, read: suspend (ScreenElement) -> String?): Pressed? {
        val around = others.map { it to read(it) }
        val number = read(field)
        currentCoroutineContext().ensureActive()
        return when {
            number.isNullOrBlank() || around.any { (_, text) -> text == null } -> Pressed.REFUSED
            PhoneNumbers.dialable(number) != digits -> Pressed.OTHER_NUMBER
            around.any { (other, text) -> AndroidDialer.showsNumber(other, text) && PhoneNumbers.dialable(text.orEmpty()) != digits } -> Pressed.OTHER_NUMBER
            else -> null
        }
    }

    /**
     * Empties [field] while it shows [digits], before a DIAL with [digits] (the controller's decision on Task 6's review):
     * Google's phone app keeps its own number empty after a DIAL with the number that its field already shows, and its call
     * button then calls no one. Kestrel tries [clear], the field's own set-text action; then [longDelete], a long press on the
     * phone app's delete key, which empties Google's field; and then [delete], one press of that key for each character left.
     *
     * A press takes a character of whatever the field holds. So before each one, after the key said that it is [ready], every
     * other field must show what it showed at the start, and [field] the number as Kestrel's own accepted presses left it: any
     * other change is someone else's, and Kestrel stops. True when the field no longer shows [digits].
     */
    suspend fun empty(
        digits: String,
        read: suspend (ScreenElement) -> String?,
        clear: suspend () -> Boolean,
        ready: suspend () -> Boolean,
        longDelete: suspend () -> Boolean,
        delete: suspend () -> Boolean,
    ): Boolean {
        val around = others.map { read(it) }
        val start = read(field) ?: return false
        if (PhoneNumbers.dialable(start) != digits) return true

        // What the field shows, null when Kestrel cannot tell, and whether the key may be pressed as far as the rest goes.
        var number: String? = digits
        var mayPress = false
        suspend fun look() {
            val key = ready()
            val now = others.map { read(it) }
            val text = read(field)
            currentCoroutineContext().ensureActive()
            // The start of a number, such as "+" alone, is none by itself.
            number = text?.let { if (it.isBlank()) "" else PhoneNumbers.dialable(it) ?: it.trim().takeIf(digits::startsWith) }
            mayPress = key && null !in now && now == around
        }

        fun gone() = number != null && number != digits
        val cleared = clear()
        look()
        if (cleared || number != digits || !mayPress) return gone()
        val held = longDelete()
        look()
        var left = number ?: return false
        if (!(if (held) digits.startsWith(left) else left == digits)) return gone()
        // Presses that the app took and whose effect the field does not show yet.
        var unseen = 0
        var presses = start.length + EXTRA_DELETES
        while (left.isNotEmpty() && mayPress && presses-- > 0 && delete()) {
            unseen++
            look()
            val now = number ?: return false
            val taken = left.length - now.length
            if (!left.startsWith(now) || taken > unseen) return gone()
            unseen -= taken
            left = now
        }
        return gone()
    }

    companion object {
        private const val GOOGLE_CALL_BUTTON = ":id/dialpad_voice_call_button"
        private val CALL_NAMES = setOf("call", "dial", "voice call")

        /**
         * The button that calls the number of [phoneApp]'s dial pad in [snapshot], in the window of its number field: Google's
         * by its view ID, and only when no element there has that ID, the one clickable element named "Call", "Dial" or "Voice
         * call" (design D11). A disabled button counts too: the dial pad's own can be the disabled one.
         */
        fun callButton(snapshot: ScreenSnapshot, phoneApp: String): CallButton {
            val window = of(snapshot, phoneApp)?.field?.windowId ?: return CallButton.None
            val own = snapshot.elements.filter { it.packageName == phoneApp && it.windowId == window }
            val buttons = own.filter { it.viewId?.endsWith(GOOGLE_CALL_BUTTON) == true }
                .ifEmpty { own.filter { it.clickable && AndroidDialer.namesOf(snapshot, it).any { name -> name in CALL_NAMES } } }
            return when (buttons.size) {
                0 -> CallButton.None
                1 -> buttons.single().takeIf { it.enabled }?.let(CallButton::One) ?: CallButton.None
                else -> CallButton.Several
            }
        }

        // Presses of the delete key beyond the field's length, for a phone app that removes a separator with its own press.
        private const val EXTRA_DELETES = 2

        /**
         * The dial pad of [phoneApp] in [snapshot], or null when it is not identified without doubt: its one field with the
         * view ID `digits`, and only when no field has that ID, its one field that takes a phone number.
         */
        fun of(snapshot: ScreenSnapshot, phoneApp: String): DialPad? {
            val fields = AndroidDialer.numberFields(snapshot, setOf(phoneApp))
            val field = fields.filter(SafetyGuard::isDigits).ifEmpty { fields.filter { it.phone } }.singleOrNull() ?: return null
            return DialPad(field, fields - field)
        }
    }
}
