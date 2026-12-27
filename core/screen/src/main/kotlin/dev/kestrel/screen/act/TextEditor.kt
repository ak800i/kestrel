package dev.kestrel.screen.act

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.read.Editor
import dev.kestrel.screen.read.LiveSnapshot
import dev.kestrel.screen.read.SnapshotCache
import dev.kestrel.screen.read.shownText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** Which clipboard action [TextEditor.clipboard] performs. */
enum class ClipboardKind { CUT, COPY, PASTE }

/**
 * A text field as the editing commands see it (design spec, section 9.7): its [text] (empty while it shows its hint), the
 * selection, whether it is a password field, has more than one line and has the focus, and its app.
 */
data class FieldState(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val password: Boolean,
    val multiLine: Boolean,
    val focused: Boolean,
    val packageName: String?,
) {
    override fun toString() =
        "FieldState(${text.length} characters, selection $selectionStart to $selectionEnd, password=$password, " +
            "multiLine=$multiLine, focused=$focused)"
}

/**
 * Every edit of a text field (design spec, section 9.7, and prototype P4), by the agent and by the text commands. Each names
 * its field and the text that it is based on, and [EditWriter] writes and verifies it: a field that holds another text, or
 * whose input is no longer its own, gets nothing, and only an edit that the field then shows counts as made. A caller that
 * keeps a history gets the text that was verified through `verified`, also when its command is cancelled meanwhile; without
 * one, nothing is there to record.
 *
 * The edits go through Kestrel's accessibility input method, with set-text as the fallback, except the agent's whole-field
 * typing, which tries set-text first. Kestrel never uses Android's movement actions or the app's own undo: it computes every
 * offset itself. The node actions are blocking binder calls on the caller's dispatcher, so callers run them on
 * `Dispatchers.IO`, and never on the main thread, which an app that does not answer would hold for up to 5 s.
 */
class TextEditor internal constructor(
    private val service: AccessibilityService,
    private val snapshots: SnapshotCache<LiveSnapshot>,
    private val own: OwnActions,
    /** Whether Kestrel's confirmation card shows, while which the agent types nothing (design D32 item 20 of sub-project 5). */
    private val cardShows: () -> Boolean,
) {
    private val writer = EditWriter(Dispatchers.IO)

    /** Apps that did not take a whole text through set-text, so that the agent types there through the input method. */
    private val inputMethodApps = ConcurrentHashMap.newKeySet<String>()

    private val session: InputSession? get() = (service.inputMethod as? SessionInputMethod)?.session

    /**
     * The live state of the field with [key], or null when it is not on the screen. A negative selection counts as the
     * cursor at the end. It has more than one line when its node says so or the input that its app started does, because
     * Compose's nodes always say one line. It is a password field when its node says so or the input does, because a
     * password that "show password" shows loses the node's flag but keeps its input type.
     */
    suspend fun read(key: String): FieldState? {
        val field = field(key) ?: return null
        val text = field.node.shownText().orEmpty()
        val (start, end) = selection(field.node, text)
        return FieldState(text, start, end, password(field, input = null), multiLine(field, input = null), field.node.isFocused, field.element.packageName)
    }

    /**
     * Gives the field with [key] the focus when it does not have it, and waits up to 2 s until its node reports it, for an
     * app that keeps the focus on the container around its editor, as Samsung Notes does (inv-oneui-a71, 4). It acts
     * only on an editable element that [expected] accepts, because a key names a position, and after a change of the
     * screen it may name another element, which a focus or a click must not reach. False when the field is gone, is no
     * longer the expected field, or does not get the focus.
     */
    suspend fun focusField(key: String, expected: (ScreenElement) -> Boolean): Boolean =
        field(key)?.takeIf { it.element.editable && expected(it.element) }?.let { focus(it) } ?: false

    /**
     * Replaces the text from [start] until [end] of the field with [key] by [replacement], and then selects
     * [selectionStart] to [selectionEnd]. [held] is the field's text on which the caller computed these offsets, as [read]
     * gave it. The input method comes first: it replaces only that range, makes the events that web pages expect, and lands
     * in the field's undo history. When the input does not start or the field keeps its text for 1 s, Kestrel sets the whole
     * new text with the set-text action instead. When the field no longer holds [held], as when an app fills in a draft or a
     * browser shows the whole address once its address bar has the focus, it changes nothing and gives [CHANGED]. A password
     * field shows only dots, so there only the length is checked, and set-text only empties it. A phone number field may
     * format the number as it goes in, so there only the dialable characters count.
     */
    suspend fun replace(
        key: String,
        held: String,
        start: Int,
        end: Int,
        replacement: String,
        selectionStart: Int,
        selectionEnd: Int,
        verified: (String) -> Unit = {},
    ): ActionResult {
        require(start in 0..end && end <= held.length) { "The range lies outside the text" }
        val field = field(key) ?: return NOT_ON_SCREEN
        return edit(field, Editor.OWNER, verified) { now, shown ->
            FieldEdit.replacing(now.text, held, start, end, replacement, selectionStart, selectionEnd, shown)
        }
    }

    /**
     * Adds [text] at the start ([atStart]) or the end of the field with [key] and keeps the text that the field holds (the
     * agent's `type_text` with `at`, plan 9B's fix round 2). [held] is the field's value in the snapshot that the caller
     * decided on. It acts only on an editable element that [expected] accepts, as [focusField] does, and gives
     * [ActionResult.FIELD_CHANGED] otherwise.
     */
    suspend fun insert(key: String, atStart: Boolean, text: String, held: String, expected: (ScreenElement) -> Boolean): ActionResult {
        if (cardShows()) return ActionResult.CARD_OPEN
        val field = field(key) ?: return NOT_ON_SCREEN
        if (!expected(field.element)) return ActionResult.FIELD_CHANGED
        return edit(field, Editor.AGENT) { now, shown -> FieldEdit.adding(now.text, held, text, atStart, shown) }
    }

    /**
     * Puts [text] in place of all that the field with [key] holds, which must still be [held], its value in the snapshot that
     * the caller decided on (the agent's `type_text`). Kestrel uses the set-text action, which needs no focus; an app that
     * does not take it gets the text through the input method, now and from then on (design spec, section 9.7). A field that
     * has gone does not count as a refusal, and Kestrel looks for it again once (section 14.3). With [expected], Kestrel
     * checks the field of every snapshot that it types into, so that a key from an older snapshot never types into another
     * field, such as one that became a password field (design D32 item 28 of sub-project 5).
     */
    suspend fun setText(key: String, text: String, held: String, expected: (ScreenElement) -> Boolean = { true }): ActionResult {
        if (cardShows()) return ActionResult.CARD_OPEN
        val result = setWhole(key, text, held, expected)
        if (result != NOT_ON_SCREEN) return result
        snapshots.invalidate()
        return setWhole(key, text, held, expected)
    }

    private suspend fun setWhole(key: String, text: String, held: String, expected: (ScreenElement) -> Boolean): ActionResult {
        var field = field(key) ?: return NOT_ON_SCREEN
        if (!expected(field.element)) return ActionResult.FIELD_CHANGED
        if (!field.element.editable) return NOT_A_FIELD
        if (!field.node.isEnabled) return DISABLED
        val shown = shown(field, input = null)
        val whole = { now: FieldNow -> FieldEdit.whole(now.text, held, text, shown) }
        val app = field.element.packageName
        val setsFirst = app == null || app !in inputMethodApps
        if (setsFirst) {
            val result = write(LiveField(field, setsPassword = true), listOf(WriteWay.NODE), Editor.AGENT, {}, whole)
            if (result != NOT_TAKEN) return result
            if (app != null) inputMethodApps += app
            // The input method types into the field that has the focus, so the field is checked once more right before.
            snapshots.invalidate()
            field = field(key) ?: return NOT_TAKEN
            if (!expected(field.element)) return NOT_TAKEN
        }
        val input = bind(field) ?: return if (setsFirst) NOT_TAKEN else NOT_CONNECTED
        val result = write(LiveField(field, input), listOf(WriteWay.COMMIT), Editor.AGENT, {}, whole)
        // The set-text action went out before, so a text that changed since can be its late effect.
        return if (setsFirst && result is ActionResult.Failed && result.untouched) ActionResult.OTHER_TEXT else result
    }

    /**
     * Empties the field with [key] through its own set-text action, without the focus, while it shows [number], whose
     * dialable characters count: a phone app's own number field, which need not be a text field.
     */
    suspend fun emptyNumber(key: String, number: String): ActionResult {
        val field = field(key) ?: return NOT_ON_SCREEN
        if (!field.node.isEnabled) return DISABLED
        return write(LiveField(field), listOf(WriteWay.NODE), Editor.OWNER, {}) { now ->
            FieldEdit(now.text, 0, now.text.length, "", 0, 0).takeIf { FieldText.dialable(now.text) == FieldText.dialable(number) }
        }
    }

    // An edit through the input that the field's app starts for it, else through set-text. [plan] is told what the field shows.
    private suspend fun edit(
        field: Field,
        by: Editor,
        verified: (String) -> Unit = {},
        plan: (now: FieldNow, shown: Shown) -> FieldEdit?,
    ): ActionResult {
        if (!field.element.editable) return NOT_A_FIELD
        if (!field.node.isEnabled) return DISABLED
        val input = bind(field)
        val shown = shown(field, input)
        return write(LiveField(field, input), ways(input), by, verified) { plan(it, shown) }
    }

    private fun ways(input: InputSession?): List<WriteWay> = if (input == null) listOf(WriteWay.NODE) else listOf(WriteWay.COMMIT, WriteWay.NODE)

    // What the field shows of a text that goes into it.
    private fun shown(field: Field, input: InputSession?): Shown = when {
        password(field, input) -> Shown.DOTS
        phone(field, input) -> Shown.NUMBER
        else -> Shown.RESULT
    }

    // The one way into [EditWriter], as one of Kestrel's own actions until the screen has settled.
    private suspend fun write(target: LiveField, ways: List<WriteWay>, by: Editor, verified: (String) -> Unit, plan: (FieldNow) -> FieldEdit?): ActionResult {
        own.begin()
        try {
            return when (val end = writer.write(target, ways, verified, plan)) {
                is EditEnd.Made -> {
                    snapshots.awaitAfterEdit(target.sent, by)
                    ActionResult.Done(if (end.way == WriteWay.COMMIT) ActionMethod.INPUT_METHOD else ActionMethod.ACTION)
                }
                EditEnd.Changed -> if (by == Editor.AGENT) ActionResult.HELD_CHANGED else CHANGED
                EditEnd.Gone -> NOT_ON_SCREEN
                EditEnd.NotTaken -> NOT_TAKEN
                EditEnd.OtherText -> if (by == Editor.AGENT) ActionResult.OTHER_TEXT else NOT_TAKEN
            }
        } finally {
            own.end()
        }
    }

    /**
     * Whether the field with [key] takes a line break as text ([InputTypes.takesLineBreaks]). A field whose node does not
     * tell gets the focus, so that its app starts the input that does. True for a field that is gone or that [expected]
     * refuses, which gets no focus: the edit that follows says so.
     */
    suspend fun takesLineBreaks(key: String, expected: (ScreenElement) -> Boolean): Boolean {
        val field = field(key)?.takeIf { it.element.editable && it.element.enabled && expected(it.element) } ?: return true
        val node = field.node
        val input = if (!node.isMultiLine && node.inputType == InputType.TYPE_NULL) bind(field) else null
        val editor = editor(field, input)
        return InputTypes.takesLineBreaks(node.isMultiLine, node.inputType, editor?.inputType, editor?.imeOptions)
    }

    /**
     * Starts a new line at the cursor with the Enter key, which every kind of multi-line field takes as a line break
     * (P4). A field with one line gets nothing, because the Enter key would submit it. [held] is the field's text from which
     * the caller expects the new line, as [read] gave it; a field that holds another text gets nothing ([CHANGED]). The field
     * may indent the new line ([Shown.INDENTED]).
     */
    suspend fun newLine(key: String, held: String, verified: (String) -> Unit = {}): ActionResult {
        val field = field(key) ?: return NOT_ON_SCREEN
        if (!field.node.isEnabled) return DISABLED
        val input = bind(field)
        val editor = editor(field, input)
        if (!multiLine(field, input)) return ONE_LINE
        if (password(field, input)) return NOT_TAKEN
        // A field that only its editor action "none" makes multi-line gets the line break as text, never the Enter key,
        // which a one-line field may take as "send" (plan 4D).
        val enterKey = field.node.isMultiLine || editor?.let { InputTypes.breakByAction(it.inputType, it.imeOptions) } != true
        return write(LiveField(field, input, enterKey = enterKey), ways(input), Editor.OWNER, verified) { now ->
            FieldEdit.replacing(now.text, held, now.selectionStart, now.selectionEnd, "\n", shown = Shown.INDENTED)
        }
    }

    /**
     * Selects [start] to [end] of the field with [key] with one set-selection action, while it still holds [held], the text on
     * which the caller computed them. `EditText` and Compose answer false when the selection is already there, which counts
     * as done.
     */
    suspend fun select(key: String, held: String, start: Int, end: Int): ActionResult {
        val field = field(key) ?: return NOT_ON_SCREEN
        if (!field.node.isEnabled) return DISABLED
        if (!FieldText.same(field.node.shownText().orEmpty(), held)) return CHANGED
        val sent = snapshots.now()
        val done = setSelection(field.node, start, end)
        if (selects(field.node, start, end)) return settled(ActionMethod.ACTION, sent)
        return if (done) settled(ActionMethod.ACTION, sent) else ActionResult.Failed("The text field refused the selection.")
    }

    /**
     * Submits the field with [key], while it still holds [held] and owns its input, with its own editor action, which the
     * input method sends as the app expects: search, go, send, done, next or previous, and in a field with more lines only
     * search, go or send. Without one, a field with one line gets the Enter key, and a field with more lines has nothing to
     * submit. When the input does not start, the IME-enter action is the fallback, never on a field with more lines, where it
     * moves the focus instead, nor on a Compose field, whose node says one line also when it has more.
     */
    suspend fun submit(key: String, held: String): ActionResult {
        val field = field(key) ?: return NOT_ON_SCREEN
        if (!field.node.isEnabled) return DISABLED
        val input = bind(field)
        val connection = input?.connection
        val multiLine = multiLine(field, input)
        val target = LiveField(field, input)
        val sent = snapshots.now()

        // The comparison and the action stay together, as in EditWriter.
        fun holds(): Boolean = target.read()?.let { FieldText.same(it.text, held) && (input == null || it.ownsInput) } == true
        if (connection != null) {
            val action = input.editor.imeOptions and EditorInfo.IME_MASK_ACTION
            // Android gives every field without an action of its own "next" or "done", also a field with more lines,
            // where Kestrel submits only with an action that sends something.
            val real = action in (if (multiLine) SENDING_ACTIONS else REAL_ACTIONS)
            if (!real && multiLine) return NO_ACTION
            if (!holds()) return CHANGED
            if (real) connection.performEditorAction(action) else connection.enter()
            return settled(ActionMethod.INPUT_METHOD, sent)
        }
        if (field.node.isMultiLine) return NO_ACTION
        // A Compose node says one line also when its field has more, so without the input Kestrel cannot tell.
        if (composed(field.node)) return NOT_CONNECTED
        if (!holds()) return CHANGED
        return if (field.node.performAction(IME_ENTER)) {
            settled(ActionMethod.ACTION, sent)
        } else {
            ActionResult.Failed("The text field refused to submit.")
        }
    }

    /**
     * Whether the field with [key] has the focus and its app started an input with the search action, as a search box
     * and a web page's search field do. It focuses nothing.
     */
    suspend fun searches(key: String): Boolean {
        val field = field(key) ?: return false
        val editor = editor(field, input = null) ?: return false
        return editor.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEARCH
    }

    /**
     * Whether the field with [key] takes a phone number, as a dialpad's number field does: its node's input type, or the
     * input that its app started for it, has the phone class. It focuses nothing.
     */
    suspend fun phone(key: String): Boolean {
        val field = field(key) ?: return false
        return phone(field, input = null)
    }

    /**
     * Whether the input that the app started last, for a field of [packageName], is a password's by its type. A password
     * that "show password" shows loses the node's flag but keeps its input type. It reads only what Kestrel's input
     * method holds, without a binder call, so the controller's thread may ask it before it shows a transcript.
     */
    fun typingPassword(packageName: String?): Boolean = startedInput(packageName)?.let(::isPassword) ?: false

    /**
     * Whether the input that the app started last, for a field of [packageName], takes a phone number by its type, as a
     * dialpad's does. As [typingPassword], it reads only what Kestrel's input method holds, without a binder call.
     */
    fun typingPhone(packageName: String?): Boolean =
        startedInput(packageName)?.let { it.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_PHONE } ?: false

    // The input that the app of [packageName] started last with Kestrel's input method, or null.
    private fun startedInput(packageName: String?): EditorInfo? = session?.editor?.takeIf { it.packageName == packageName }

    /**
     * Cuts, copies or pastes in the field with [key], while it still holds [held], the text that the caller read. These actions
     * act only on the field that has the focus (research r17), so Kestrel focuses it first. Cut and copy need a selection,
     * because Chrome answers true for an empty one and does nothing. Android does not let Kestrel read the clipboard, so a
     * paste has no result that Kestrel could plan: the field must show some text in place of the selection and nothing else
     * changed ([Shown.PASTED]), and [verified] never gets it, because another change could look the same.
     */
    suspend fun clipboard(key: String, held: String, kind: ClipboardKind, verified: (String) -> Unit = {}): ActionResult {
        val field = field(key) ?: return NOT_ON_SCREEN
        if (!field.node.isEnabled) return DISABLED
        if (!focus(field)) return ActionResult.Failed("The text field did not take the focus.")
        val text = field.node.shownText().orEmpty()
        val (start, end) = selection(field.node, text)
        if (kind != ClipboardKind.PASTE && start == end) return SELECT_FIRST
        return when (kind) {
            ClipboardKind.COPY -> {
                if (!FieldText.same(text, held)) return CHANGED
                val sent = snapshots.now()
                if (!field.node.performAction(AccessibilityNodeInfo.ACTION_COPY)) return ActionResult.Failed("The text field refused the action.")
                settled(ActionMethod.ACTION, sent)
            }
            ClipboardKind.CUT -> write(LiveField(field, action = AccessibilityNodeInfo.ACTION_CUT), listOf(WriteWay.NODE), Editor.OWNER, verified) { now ->
                FieldEdit.replacing(now.text, held, now.selectionStart, now.selectionEnd, "", shown = shown(field, input = null)).takeIf { now.selectionStart < now.selectionEnd }
            }
            ClipboardKind.PASTE -> write(LiveField(field, action = AccessibilityNodeInfo.ACTION_PASTE), listOf(WriteWay.NODE), Editor.OWNER, {}) { now ->
                FieldEdit.replacing(now.text, held, now.selectionStart, now.selectionEnd, "", shown = Shown.PASTED)
            }
        }
    }

    /**
     * Types [text] at the cursor of the field with [key], which holds [held], through the input method alone. Password fields
     * need it, because Kestrel never sets a password whole; while the field shows dots, only the length is checked.
     */
    suspend fun typeAtCursor(key: String, held: String, text: String): ActionResult =
        atCursor(key) { now, shown -> FieldEdit.replacing(now.text, held, now.selectionStart, now.selectionEnd, text, shown = shown) }

    /**
     * Deletes the selection, or else [count] characters before the cursor, of the field with [key], which holds [held],
     * through the input method alone, as in [typeAtCursor].
     */
    suspend fun deleteBeforeCursor(key: String, held: String, count: Int): ActionResult {
        var nothing = false
        val result = atCursor(key) { now, shown ->
            val start = if (now.selectionStart < now.selectionEnd) now.selectionStart else maxOf(0, now.selectionStart - count)
            nothing = start == now.selectionEnd
            if (nothing) null else FieldEdit.replacing(now.text, held, start, now.selectionEnd, "", shown = shown)
        }
        return if (nothing) ActionResult.Failed("There is nothing before the cursor.") else result
    }

    private suspend fun atCursor(key: String, plan: (now: FieldNow, shown: Shown) -> FieldEdit?): ActionResult {
        val field = field(key) ?: return NOT_ON_SCREEN
        if (!field.node.isEnabled) return DISABLED
        val input = bind(field) ?: return NOT_CONNECTED
        val shown = shown(field, input)
        return write(LiveField(field, input), listOf(WriteWay.COMMIT), Editor.OWNER, {}) { plan(it, shown) }
    }

    private class Field(val element: ScreenElement, val node: AccessibilityNodeInfo)

    /** The field with [key] in the current snapshot, with its live node. */
    private suspend fun field(key: String): Field? {
        val live = snapshots.current()
        val element = live.snapshot.element(key) ?: return null
        val node = live.node(key) ?: return null
        return if (node.refresh()) Field(element, node) else null
    }

    /**
     * Gives [field] the focus and binds it to the input that its app starts for it ([InputBinder]), for up to 2 s. Null when
     * no input starts or the field does not get the focus. The app may start another input at any time after it, which
     * [LiveField.read] sees.
     */
    private suspend fun bind(field: Field): InputSession? {
        if (!field.node.refresh()) return null
        val focused = field.node.isFocused
        val stale = if (focused) null else session?.generation
        if (!focused && !field.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
            field.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val generation = InputBinder().bind(stale) {
            val input = session?.takeIf { it.connection != null && of(field, it.editor) }
            val hasFocus = field.node.refresh() && field.node.isFocused
            InputBinder.Look(input?.generation, hasFocus && session?.generation == input?.generation)
        }
        return session?.takeIf { it.generation == generation }
    }

    // Whether [editor] can be [field]'s. A window without a text field also starts an input, but with the type 0 and no
    // connection (P4).
    private fun of(field: Field, editor: EditorInfo): Boolean =
        editor.packageName == field.element.packageName && editor.inputType != InputType.TYPE_NULL

    // Compose offers its semantics ID as extra data on every node (androidx.compose.ui.platform, ExtraDataIdKey).
    private fun composed(node: AccessibilityNodeInfo): Boolean = node.availableExtraData.any { it.startsWith(COMPOSE_EXTRA_DATA) }

    /** Focuses [field] when it does not have the focus, and waits up to 2 s until it has. */
    private suspend fun focus(field: Field): Boolean {
        if (field.node.isFocused) return true
        if (!field.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) field.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return withTimeoutOrNull(INPUT_START_MILLIS) {
            while (!(field.node.refresh() && field.node.isFocused)) delay(POLL_MILLIS)
            true
        } ?: false
    }

    /**
     * Whether the field is a password field: its node says so, or the input that its app started does. A password that
     * "show password" shows loses the node's flag, but its input keeps the password's type.
     */
    private fun password(field: Field, input: InputSession?): Boolean = field.node.isPassword || editor(field, input)?.let(::isPassword) == true

    /** What the app says about the field in [input], or in the input that runs while the field has the focus; null before that. */
    private fun editor(field: Field, input: InputSession?): EditorInfo? =
        input?.editor ?: session?.editor?.takeIf { field.node.isFocused && of(field, it) }

    /**
     * Whether the field has more than one line: its node says so, or the input that its app started does, because Compose's
     * nodes always say one line (P4).
     */
    private fun multiLine(field: Field, input: InputSession?): Boolean =
        field.node.isMultiLine || editor(field, input)?.let { InputTypes.multiLine(it.inputType, it.imeOptions) } == true

    // Not the visible-password variation: apps use it to turn suggestions off in fields that are no passwords.
    private fun isPassword(editor: EditorInfo): Boolean =
        editor.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION) in PASSWORD_TYPES

    /**
     * [field] for [EditWriter], with the [input] that its app started for it, or null. A new line goes to the connection as the
     * Enter key ([enterKey]) or as text. [action] is the field's own action that makes the edit, set-text when null.
     */
    private inner class LiveField(
        private val field: Field,
        private val input: InputSession? = null,
        private val enterKey: Boolean = false,
        private val setsPassword: Boolean = false,
        private val action: Int? = null,
    ) : EditedField {
        /** The time right before the newest write. */
        var sent = 0L
            private set

        override fun read(): FieldNow? {
            if (!field.node.refresh()) return null
            val text = field.node.shownText().orEmpty()
            val (start, end) = selection(field.node, text)
            return FieldNow(text, start, end, ownsInput = input != null && field.node.isFocused && session?.generation == input.generation)
        }

        override fun send(edit: FieldEdit, way: WriteWay): Boolean {
            sent = snapshots.now()
            return if (way == WriteWay.COMMIT) commit(edit) else act(edit)
        }

        private fun commit(edit: FieldEdit): Boolean {
            val connection = input?.connection ?: return false
            if (enterKey) {
                connection.enter()
                return true
            }
            connection.setSelection(edit.start, edit.end)
            connection.commitText(edit.replacement, 1, null)
            // The commit leaves the cursor there already; a field that formats its text puts it after the formatting.
            if (edit.selectionStart != edit.selectionEnd || edit.selectionStart != edit.start + edit.replacement.length) {
                connection.setSelection(edit.selectionStart, edit.selectionEnd)
            }
            return true
        }

        private fun act(edit: FieldEdit): Boolean {
            if (action != null) return own.node(OwnActions.kindOf(action)) { field.node.performAction(action) }
            // The text commands never set a password whole, because they know only its dots; they only empty the field.
            if (edit.shown == Shown.DOTS && !setsPassword && edit.result.isNotEmpty()) return false
            // Compose reads the argument as a String, so it must be one (research r17).
            val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, edit.result) }
            val set = own.node(OwnActions.Kind.SET_TEXT) { field.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments) }
            if (set) setSelection(field.node, edit.selectionStart, edit.selectionEnd)
            return set
        }
    }

    /**
     * Whether the field takes a phone number, as a dialpad's number field does: its node's input type, or the input that
     * its app started for it, has the phone class.
     */
    private fun phone(field: Field, input: InputSession?): Boolean =
        listOfNotNull(field.node.inputType, editor(field, input)?.inputType).any { it and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_PHONE }

    private fun setSelection(node: AccessibilityNodeInfo, start: Int, end: Int): Boolean {
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, minOf(start, end))
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, maxOf(start, end))
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** The node's selection, with a negative one as the cursor at the end, in order and within [text]. */
    private fun selection(node: AccessibilityNodeInfo, text: String): Pair<Int, Int> {
        val start = node.textSelectionStart
        val end = node.textSelectionEnd
        if (start < 0 || end < 0) return text.length to text.length
        return minOf(start, end).coerceAtMost(text.length) to maxOf(start, end).coerceAtMost(text.length)
    }

    private suspend fun selects(node: AccessibilityNodeInfo, start: Int, end: Int): Boolean =
        waitFor { node.refresh() && node.textSelectionStart == start && node.textSelectionEnd == end }

    /**
     * Checks [condition] every 50 ms for up to 1 s: an edit shows within 300 to 400 ms (P4), and a web page's field
     * reports the focus about 50 ms after its input has started.
     */
    private suspend fun waitFor(condition: () -> Boolean): Boolean {
        repeat(READ_BACK_TRIES) {
            if (condition()) return true
            delay(POLL_MILLIS)
        }
        return condition()
    }

    private fun InputMethod.AccessibilityInputConnection.enter() {
        val now = SystemClock.uptimeMillis()
        sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
        sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
    }

    /**
     * Waits until the screen has been quiet after the action, within the command's `QuietBudget` (design spec, section 9.3),
     * counting the app's first reaction from [sent], right before the action went to Android, also during its read-back.
     */
    private suspend fun settled(method: ActionMethod, sent: Long): ActionResult {
        snapshots.awaitAfterAction(sent)
        return ActionResult.Done(method)
    }

    companion object {
        /** The reasons that the text commands tell the owner (design spec, section 9.7). */
        val ONE_LINE = ActionResult.Failed("This field has only one line.")
        val NO_ACTION = ActionResult.Failed("This field has no action to submit.")
        val SELECT_FIRST = ActionResult.Failed("Select some text first.")
        val NOT_TAKEN = ActionResult.Failed("The text field didn't take the change.")

        /** The field's text or its input changed between the command's read and the edit, so nothing was sent. */
        val CHANGED = ActionResult.Failed("The text changed. Say it again.", untouched = true)

        private val NOT_ON_SCREEN = ActionResult.Failed("The text field is not on the screen.", untouched = true)
        private val NOT_A_FIELD = ActionResult.Failed("The element is not a text field.", untouched = true)
        private val DISABLED = ActionResult.Failed("The text field is disabled.", untouched = true)
        private val NOT_CONNECTED = ActionResult.Failed("The text field did not connect to Kestrel's input method.", untouched = true)
        private val IME_ENTER = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        private val SENDING_ACTIONS = setOf(EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_SEND)
        private val PASSWORD_TYPES = setOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        private val REAL_ACTIONS = setOf(
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_NEXT,
            EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_PREVIOUS,
        )
        private const val COMPOSE_EXTRA_DATA = "androidx.compose.ui.semantics."
        private const val INPUT_START_MILLIS = 2_000L
        private const val READ_BACK_TRIES = 20
        private const val POLL_MILLIS = 50L
    }
}
