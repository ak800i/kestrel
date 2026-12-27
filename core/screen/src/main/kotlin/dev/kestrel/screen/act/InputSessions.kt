package dev.kestrel.screen.act

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.delay

/**
 * An input that an app started for its focused field with Kestrel's input method. Each start has its own [generation], also a
 * restart, because Android also reports a move to another field of the same window as a restart.
 */
internal class InputSession(val generation: Long, val editor: EditorInfo, val connection: InputMethod.AccessibilityInputConnection?)

/** Kestrel's accessibility input method, which keeps the input that runs now, for any thread to read. */
class SessionInputMethod(service: AccessibilityService) : InputMethod(service) {
    private var starts = 0L

    /** The newest input, or null while none runs. Android changes it on the main thread. */
    @Volatile
    internal var session: InputSession? = null
        private set

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        session = InputSession(++starts, attribute, currentInputConnection)
    }

    override fun onFinishInput() {
        session = null
    }
}

/**
 * Finds the input that belongs to one field. An input names no field, and it starts a moment after its field got the focus, so
 * the newest input can still be another field's. It counts as the field's once the field had the focus at two looks in a row,
 * [pollMillis] apart, with the same input. An app drops what comes through the input of a field that it has left, so an older
 * input than that writes nothing.
 */
internal class InputBinder(private val tries: Int = 40, private val pollMillis: Long = 50) {
    /** The [generation] of the input that the field's app runs, or null without one, and whether the field was [focused] with it. */
    data class Look(val generation: Long?, val focused: Boolean)

    /** The field's input, or null when none came in time; [stale] is the input from before Kestrel gave the field the focus. */
    suspend fun bind(stale: Long?, look: () -> Look): Long? {
        var last: Long? = null
        repeat(tries) {
            val now = look()
            val generation = now.generation?.takeIf { now.focused && it != stale }
            if (generation != null && generation == last) return generation
            last = generation
            delay(pollMillis)
        }
        return null
    }
}
