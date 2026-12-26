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
 *
 * A text is known by its view ID, or without one by its class and bounds; a place that more than one text holds, as the
 * rows of a list share their IDs, tells no text apart, so it is no readout (plan 9B, A79). The readout's digits reach the
 * model only as the screens' own redaction passes left them: a text that a pass changed, such as a one-time code that the
 * tap replaced, a text that the passes did not read, and a password or data-sensitive element make no readout at all.
 */
internal object DigitReadout {
    /**
     * The readout's digits before and after a tap, and the digit that the key shows, if any; [was] comes from the texts with the
     * keys [wasKeys] before the tap, and [now] from those with [nowKeys] after it.
     */
    data class Change(val was: String, val now: String, val digit: Char?, val wasKeys: Set<String>, val nowKeys: Set<String>) {
        /** Whether the readout shows what the digits before followed by the key's digit give. */
        val follows: Boolean get() = digit == null || now == normal(was + digit)

        /**
         * Whether the model may read the change: each of its texts went through its screen's redaction pass unchanged, which
         * [shownBefore] and [shownAfter] name by key (`ObservationTable.plainKeys`).
         */
        fun shownIn(shownBefore: Set<String>, shownAfter: Set<String>): Boolean = shownBefore.containsAll(wasKeys) && shownAfter.containsAll(nowKeys)

        override fun toString(): String = "Change(was=${was.length}, now=${now.length}, digit=${digit != null}, follows=$follows)"
    }

    /** A tap of [key] on [before] that may have changed a readout, which the observation of the screen after it decides. */
    class Tap(val before: ScreenSnapshot, val key: String?) {
        override fun toString(): String = "Tap(key=${key != null})"
    }

    /** The change of the readout of [key]'s window from [before] to [after], or null when there is none or a text of it is a secret's field. */
    fun of(before: ScreenSnapshot, after: ScreenSnapshot, key: String?): Change? {
        val pressed = key?.let(before::element) ?: return null
        val digit = pressed.label?.trim()?.singleOrNull()?.takeIf { it in '0'..'9' }
        val window = pressed.windowId
        val old = places(before, window)
        // Only a text that was there before the tap can be a readout that it changed; a text that came with it is new content.
        val changed = places(after, window).values.mapNotNull { now -> old[slot(now)]?.takeIf { it.text != now.text }?.let { was -> was to now } }
        if (changed.isEmpty() || changed.any { (was, now) -> secret(was) || secret(now) }) return null
        val now = ReadingOrder.of(changed.map { it.second }) { it.bounds }.joinToString("") { digits(it.text) }
        val was = ReadingOrder.of(changed.map { it.first }) { it.bounds }.joinToString("") { digits(it.text) }
        return Change(normal(was), normal(now), digit, changed.map { it.first.key }.toSet(), changed.map { it.second.key }.toSet())
    }

    // The readout's texts of [window] by their places, each place held by one text only.
    private fun places(snapshot: ScreenSnapshot, window: Int): Map<String, ScreenElement> =
        snapshot.elements.filter { readout(it, window) }.groupBy(::slot).filterValues { it.size == 1 }.mapValues { it.value.single() }

    // A text of [window] without an action of its own that holds a digit.
    private fun readout(element: ScreenElement, window: Int): Boolean =
        element.windowId == window && !element.isActionable && element.text?.any { it in '0'..'9' } == true

    private fun secret(element: ScreenElement): Boolean = element.password || element.dataSensitive

    // Where a readout sits: its view ID, or without one its class and bounds; its key holds its text, which the tap changes.
    private fun slot(element: ScreenElement): String = element.viewId ?: "${element.className}@${element.bounds}"

    private fun digits(text: String?): String = text.orEmpty().filter { it in '0'..'9' }

    private fun normal(digits: String): String = digits.trimStart('0')
}
