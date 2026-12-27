package dev.kestrel.screen.act

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** An edit of a field that holds [before]: [replacement] in place of its text from [start] until [end], then the selection. */
internal data class FieldEdit(
    val before: String,
    val start: Int,
    val end: Int,
    val replacement: String,
    val selectionStart: Int,
    val selectionEnd: Int,
) {
    val result: String get() = before.substring(0, start) + replacement + before.substring(end)

    override fun toString(): String = "FieldEdit(before=${before.length} characters, $start to $end, replacement=${replacement.length} characters)"

    companion object {
        /**
         * The replacement of a range that was computed on [held], for a field that holds [now]; null when that is another text,
         * on which the range names other characters. A [password] field shows only dots, so there only the length counts.
         */
        fun replacing(
            now: String,
            held: String,
            password: Boolean,
            start: Int,
            end: Int,
            replacement: String,
            selectionStart: Int,
            selectionEnd: Int,
        ): FieldEdit? {
            val same = if (password) now.length == held.length else sameText(now, held)
            return if (same) FieldEdit(now, start, end, replacement, selectionStart, selectionEnd) else null
        }

        /** Whether two texts are the same, as web editors turn a space next to new words into a no-break space, or back. */
        fun sameText(shown: String, expected: String): Boolean = shown.replace('\u00A0', ' ') == expected.replace('\u00A0', ' ')
    }
}

/** How an edit ended. */
internal enum class EditEnd {
    /** The field shows the edit that the input connection took. */
    COMMITTED,

    /** The field shows the edit that the set-text action made. */
    SET,

    /** Nothing was written, because the field no longer held the text that the edit was planned on. */
    CHANGED,

    /** Nothing was written, because the field was gone. */
    GONE,

    /** The field still holds its text from before the edit. */
    NOT_TAKEN,

    /** Kestrel wrote, and the field shows neither its text from before nor the edit's result, or it is gone. */
    OTHER_TEXT,
}

/** The field of an edit, as [EditWriter] reads and writes it. */
internal interface EditedField {
    /** Whether the field's app takes the edit through its input connection. */
    val connected: Boolean

    /** The field's text now, read from its app, or null when the field is gone. */
    fun read(): String?

    /** Gives [edit] to the input connection. */
    fun commit(edit: FieldEdit)

    /** Sets the field's whole text to [edit]'s result; false when the field refuses it. */
    fun set(edit: FieldEdit): Boolean

    /** Whether the field comes to show [edit]'s result within the time of a read-back. */
    suspend fun shows(edit: FieldEdit): Boolean
}

/**
 * Writes an edit so that it never goes into a text that it was not planned on, by one rule for both ways: right before each
 * write, Kestrel reads the field again and plans the edit on that text, and nothing can suspend in between. Android offers no
 * write that depends on the field's text, so an app can still change it in that moment; only the read-back finds that, and
 * such an edit never counts as made. All of it runs on [io], a dispatcher for blocking calls: a read of the field waits up to
 * 5 s for an app that does not answer, and the calls of the input connection may come from any thread.
 */
internal class EditWriter(private val io: CoroutineDispatcher) {
    private sealed interface Attempt {
        /** Nothing was written. */
        class Stopped(val end: EditEnd) : Attempt

        class Made(val edit: FieldEdit, val taken: Boolean) : Attempt
    }

    /** Writes what [plan] makes of the text that [field] holds; null stops the edit, because it was planned on another text. */
    suspend fun write(field: EditedField, plan: (String) -> FieldEdit?): EditEnd = withContext(io) {
        if (field.connected) {
            val commit = attempt(field, plan) {
                field.commit(it)
                true
            }
            when (commit) {
                is Attempt.Stopped -> return@withContext commit.end
                is Attempt.Made -> if (field.shows(commit.edit)) return@withContext EditEnd.COMMITTED
            }
        }
        when (val set = attempt(field, plan, field::set)) {
            is Attempt.Stopped -> if (field.connected) EditEnd.OTHER_TEXT else set.end
            is Attempt.Made -> when {
                !set.taken -> EditEnd.NOT_TAKEN
                field.shows(set.edit) -> EditEnd.SET
                field.read()?.let(plan) != null -> EditEnd.NOT_TAKEN
                else -> EditEnd.OTHER_TEXT
            }
        }
    }

    // It cannot suspend, so that the comparison and the write stay together.
    private fun attempt(field: EditedField, plan: (String) -> FieldEdit?, put: (FieldEdit) -> Boolean): Attempt {
        val now = field.read() ?: return Attempt.Stopped(EditEnd.GONE)
        val edit = plan(now) ?: return Attempt.Stopped(EditEnd.CHANGED)
        return Attempt.Made(edit, put(edit))
    }
}
