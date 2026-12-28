package dev.kestrel.screen.act

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** How an edit goes into a field. */
internal enum class WriteWay {
    /** Through the input connection, which takes it for the field that has the focus. */
    COMMIT,

    /** Through an action of the field's own node, which names the field itself. */
    NODE,
}

/**
 * A field right before a write: its text, its selection, and whether it [ownsInput]: it has the focus, and the input that
 * Kestrel connected to for it is still the newest one.
 */
internal data class FieldNow(val text: String, val selectionStart: Int, val selectionEnd: Int, val ownsInput: Boolean) {
    override fun toString(): String = "FieldNow(${text.length} characters, $selectionStart to $selectionEnd, ownsInput=$ownsInput)"
}

/** The one field of an edit, as [EditWriter] reads and writes it. */
internal interface EditedField {
    /** The field now, read from its app, or null when it is gone. */
    fun read(): FieldNow?

    /** Sends [edit] by [way]; false when the field refused it. */
    fun send(edit: FieldEdit, way: WriteWay): Boolean
}

/** How an edit ended. */
internal sealed interface EditEnd {
    /** The read-back showed the edit as [text]. */
    data class Made(val way: WriteWay, val text: String) : EditEnd {
        override fun toString(): String = "Made(way=$way, ${text.length} characters)"
    }

    /** Nothing was sent: the field held another text than the edit was planned on, or its input was no longer its own. */
    data object Changed : EditEnd

    /** Nothing was sent, because the field was gone. */
    data object Gone : EditEnd

    /** Nothing was sent, because the field holds, or would hold, more text than Android gives whole ([FieldText.mayBeCut]). */
    data object TooLong : EditEnd

    /** The field still holds its text from before the edit. */
    data object NotTaken : EditEnd

    /** Kestrel sent the edit, and nothing shows that the field took it as planned. */
    data object OtherText : EditEnd
}

/**
 * Every write of Kestrel's into a text field, by one rule (design spec, section 9.7). An edit names its field, and its plan
 * gives one result for the text that it is based on, or null for another text. Right before each write, Kestrel reads the
 * field again, with nothing in between that can suspend; a write through the input connection also needs the field to own the
 * input, and so does every write after one, because that one may have gone elsewhere. After the write, only a field that shows
 * the planned result ([FieldEdit.matches]) took the edit, and only that text goes to `verified`, also when the command was
 * cancelled meanwhile. Android offers no write that depends on the field's text, so a change in that very moment shows only in
 * the read-back.
 *
 * A command that was cancelled before the write writes nothing: the read can take longer than a cancelled command keeps the
 * screen. A text that Android may have cut ([FieldText.mayBeCut]) is no base for an edit, one so long is no result, and a
 * read-back of one verifies nothing.
 *
 * All of it runs on [io], a dispatcher for blocking calls: a read of the field waits up to 5 s for an app that does not
 * answer, and the calls of the input connection may come from any thread. The read-back reads again every [pollMillis], up to
 * [tries] times.
 */
internal class EditWriter(private val io: CoroutineDispatcher, private val tries: Int = 20, private val pollMillis: Long = 50) {
    private sealed interface Attempt {
        class Stopped(val end: EditEnd) : Attempt

        class Sent(val edit: FieldEdit, val taken: Boolean) : Attempt
    }

    /** Writes what [plan] makes of [field]'s text by the first of [ways] that the field takes. */
    suspend fun write(field: EditedField, ways: List<WriteWay>, verified: (String) -> Unit, plan: (FieldNow) -> FieldEdit?): EditEnd = withContext(io) {
        var sent = false
        var committed = false
        for (way in ways) {
            committed = committed || way == WriteWay.COMMIT
            when (val attempt = attempt(field, coroutineContext, ownsInput = committed, plan) { field.send(it, way) }) {
                is Attempt.Stopped -> return@withContext if (sent) EditEnd.OtherText else attempt.end
                is Attempt.Sent -> {
                    sent = true
                    val text = if (attempt.taken) withContext(NonCancellable) { shown(field, attempt.edit)?.also(verified) } else null
                    if (text != null) return@withContext EditEnd.Made(way, text)
                }
            }
        }
        val now = field.read()
        if (now != null && (now.ownsInput || !committed) && !FieldText.mayBeCut(now.text) && plan(now) != null) EditEnd.NotTaken else EditEnd.OtherText
    }

    /**
     * Runs [action], which changes no text, such as a submit or a selection, by the same rule: right after a read, only while
     * [field] still holds [held] and, with [ownsInput], its input. Null when the field took it.
     */
    suspend fun act(field: EditedField, held: String, ownsInput: Boolean, action: () -> Boolean): EditEnd? = withContext(io) {
        when (val attempt = attempt(field, coroutineContext, ownsInput, { FieldEdit.replacing(it.text, held, 0, 0, "") }) { action() }) {
            is Attempt.Stopped -> attempt.end
            is Attempt.Sent -> if (attempt.taken) null else EditEnd.NotTaken
        }
    }

    // It cannot suspend, so that the comparison and the write stay together. [context] is the command's, which a cancel ends.
    private fun attempt(
        field: EditedField,
        context: CoroutineContext,
        ownsInput: Boolean,
        plan: (FieldNow) -> FieldEdit?,
        send: (FieldEdit) -> Boolean,
    ): Attempt {
        val now = field.read() ?: return Attempt.Stopped(EditEnd.Gone)
        if (ownsInput && !now.ownsInput) return Attempt.Stopped(EditEnd.Changed)
        if (FieldText.mayBeCut(now.text)) return Attempt.Stopped(EditEnd.TooLong)
        val edit = plan(now) ?: return Attempt.Stopped(EditEnd.Changed)
        if (FieldText.mayBeCut(edit.result)) return Attempt.Stopped(EditEnd.TooLong)
        // The last thing before the write: nothing that takes time may stand in between.
        context.ensureActive()
        return Attempt.Sent(edit, send(edit))
    }

    private suspend fun shown(field: EditedField, edit: FieldEdit): String? {
        repeat(tries) {
            read(field, edit)?.let { return it }
            delay(pollMillis)
        }
        return read(field, edit)
    }

    // The field's text when it shows [edit]; a text that may be cut shows nothing of its end.
    private fun read(field: EditedField, edit: FieldEdit): String? = field.read()?.text?.takeIf { !FieldText.mayBeCut(it) && edit.matches(it) }
}
