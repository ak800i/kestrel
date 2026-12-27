package dev.kestrel.app.commands

import dev.kestrel.commands.edit.TextState
import dev.kestrel.screen.act.FieldText

/**
 * The edits of one command in one field that held [before], as the editor verified them. A command of more parts, such as a
 * dictation with new lines, plans each part on the [text] that the last one left, and the history gets one entry for all of
 * them, only while the field still shows that text ([toRecord]): any other text has a change in it that is not Kestrel's.
 */
internal class CommandEdits(private val before: TextState) {
    /** The field's text after the last verified edit, or the text from before the command until there is one. */
    @Volatile
    var text: String = before.text
        private set

    @Volatile
    var edited = false
        private set

    /** The editor verified an edit, after which the field shows [text]. */
    fun verified(text: String) {
        this.text = text
        edited = true
    }

    /** Whether the next part may be planned on [now]: the field still shows what the last verified edit left. */
    fun holds(now: String): Boolean = FieldText.same(now, text)

    /** What the history records as the state after the command, given the field's state [now], or null for no entry. */
    fun toRecord(now: TextState?): TextState? = now?.takeIf { edited && holds(it.text) && it.text != before.text }

    override fun toString(): String = "CommandEdits(${text.length} characters, edited=$edited)"
}
