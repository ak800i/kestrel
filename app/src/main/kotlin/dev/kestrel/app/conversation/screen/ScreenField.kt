package dev.kestrel.app.conversation.screen

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle

/**
 * The conversation screen's field: the one place of its words, which the screen draws and which survive a rotation and the
 * end of the process in [saved]. [composing] hears whether the owner is writing (design 6.2 of sub-project 7), which is the
 * field's text itself at that moment, read while the screen is in front. No copy of it waits for the screen to draw, because
 * a screen that Send takes to the back draws nothing more. The main thread calls it.
 */
internal class ScreenField(private val saved: SavedStateHandle, private val composing: (Boolean) -> Unit) {
    private var front = false
    private var words by mutableStateOf(saved.get<String>(KEY).orEmpty())

    var text: String
        get() = words
        set(value) {
            val had = words.isNotBlank()
            words = value
            saved[KEY] = value
            if (value.isNotBlank() != had) tell()
        }

    /** Gives the words to [give], and empties the field when it took them. */
    fun send(give: (String) -> Boolean) {
        if (give(text)) text = ""
    }

    fun inFront(inFront: Boolean) {
        front = inFront
        tell()
    }

    private fun tell() = composing(front && text.isNotBlank())

    // The words stay out of every log.
    override fun toString(): String = "ScreenField(${words.length} chars, front=$front)"

    private companion object {
        const val KEY = "field"
    }
}
