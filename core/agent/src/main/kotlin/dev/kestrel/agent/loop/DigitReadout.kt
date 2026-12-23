package dev.kestrel.agent.loop

import dev.kestrel.screen.model.ReadingOrder
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot

/**
 * What a tap did to a readout that shows digits, such as a timer's or a calculator's display (plan 9B, A78): after a key that
 * shows one digit, or any tap that changes such a readout, the result names the readout's digits before and after, and says
 * when they are not the digits before followed by the key pressed, so that a wrong key or a press that the app took twice
 * shows at once, and a repair keeps the digits that were right. The readout is every text of the tapped element's window
 * that holds a digit, has no action of its own, was there before the tap and changed with it, on the same screen, read in
 * reading order; its digits are compared without the leading zeros that a fixed-width display shows.
 */
internal object DigitReadout {
    /** The readout's digits before and after a tap of [key] on [before], and the digit that the key shows, if any. */
    data class Change(val was: String, val now: String, val digit: Char?) {
        /** Whether the readout shows what the digits before followed by the key's digit give. */
        val follows: Boolean get() = digit == null || now == normal(was + digit)

        override fun toString(): String = "Change(was=${was.length}, now=${now.length}, digit=${digit != null}, follows=$follows)"
    }

    fun of(before: ScreenSnapshot, after: ScreenSnapshot, key: String?): Change? {
        val pressed = key?.let(before::element) ?: return null
        val digit = pressed.label?.trim()?.singleOrNull()?.takeIf { it in '0'..'9' }
        val window = pressed.windowId
        val old = before.elements.filter { readout(it, window) }.associateBy(::slot)
        // Only a text that was there before the tap can be a readout that it changed; a text that came with it is new content.
        val changed = after.elements.filter { readout(it, window) && old[slot(it)].let { was -> was != null && was.text != it.text } }
        if (changed.isEmpty()) return null
        val now = ReadingOrder.of(changed) { it.bounds }.joinToString("") { digits(it.text) }
        val was = ReadingOrder.of(changed.mapNotNull { old[slot(it)] }) { it.bounds }.joinToString("") { digits(it.text) }
        return Change(normal(was), normal(now), digit)
    }

    // A text of [window] without an action of its own that holds a digit.
    private fun readout(element: ScreenElement, window: Int): Boolean =
        element.windowId == window && !element.isActionable && element.text?.any { it in '0'..'9' } == true

    // Where a readout sits: its view ID, or without one its class and bounds; its key holds its text, which the tap changes.
    private fun slot(element: ScreenElement): String = element.viewId ?: "${element.className}@${element.bounds}"

    private fun digits(text: String?): String = text.orEmpty().filter { it in '0'..'9' }

    private fun normal(digits: String): String = digits.trimStart('0')
}
