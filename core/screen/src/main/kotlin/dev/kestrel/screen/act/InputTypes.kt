package dev.kestrel.screen.act

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** What an app's input says about its field (design spec, section 9.7), from the numbers of its EditorInfo. */
internal object InputTypes {
    /**
     * Whether an input of [inputType] and [imeOptions] takes the Enter key as a line break: a text input with the
     * multi-line flag, or one whose editor action is IME_ACTION_NONE, whose Enter key submits nothing, as Samsung Notes'
     * body (inv-oneui-a71, 4). The IME multi-line flag means that the field itself has one line (InputType).
     */
    fun multiLine(inputType: Int, imeOptions: Int): Boolean =
        inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 || imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_NONE)

    /**
     * Whether a field takes a line break as text (spec 11.4): its node says that it has more than one line; else as the
     * input that its app started for it says ([editorType] and [imeOptions], null before that); else by its node's input
     * type, which an `EditText` always gives with its true multi-line flag. True when nothing tells, as for a Compose field
     * whose input did not start: its node says one line also when it has more (P4).
     */
    fun takesLineBreaks(nodeMultiLine: Boolean, nodeType: Int, editorType: Int?, imeOptions: Int?): Boolean = when {
        nodeMultiLine -> true
        editorType != null -> multiLine(editorType, imeOptions ?: 0)
        else -> nodeType == InputType.TYPE_NULL
    }

    /**
     * Whether only the editor action "none" makes the input take a line break, because it has no multi-line flag. Such a
     * field may still have one line, whose app may take the Enter key as "send", so Kestrel types the line break as text
     * there and never presses Enter (plan 4D).
     */
    fun breakByAction(inputType: Int, imeOptions: Int): Boolean =
        multiLine(inputType, imeOptions) && inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0
}
