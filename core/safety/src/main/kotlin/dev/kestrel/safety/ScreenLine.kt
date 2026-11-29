package dev.kestrel.safety

/**
 * One line of a screen for the redactor's one pass ([Redactor.screen]; spec 12.6): an element's line of the observation
 * or an OCR box, given in the screen's one reading order (`ReadingOrder` of `:core:screen-model`). [visualLine] numbers
 * the visual line on which it stands, which the lines of one visual line share; [context] holds the indices of the other
 * lines whose keywords count for its codes, such as the row that holds it; [continues] says that it goes on from the
 * line before it as the next line of one wrapped paragraph does (`ReadingOrder.continues`); [interactive] says that its
 * element, or an ancestor that receives its click, is clickable or editable; and [adjacent] says that it stands right
 * after the line before it on the same visual line (`ReadingOrder.adjacent`). The visual lines are numbered from 0 in
 * reading order.
 */
class ScreenLine(
    val parts: List<Part>,
    val visualLine: Int,
    val context: List<Int> = emptyList(),
    val continues: Boolean = false,
    val interactive: Boolean = false,
    val adjacent: Boolean = false,
) {
    /** A text of the line and its [role] on the screen. */
    class Part(val text: String, val role: Role = Role.TEXT) {
        /** Whether the screen shows the text as the line's content. */
        val shown: Boolean get() = role != Role.ASIDE

        override fun toString(): String = "Part(length=${text.length}, role=$role)"
    }

    /**
     * What a text is on the screen (spec 12.6), from the structure that the screen gives: whether the screen shows it, and
     * whether it is interactive.
     */
    enum class Role {
        /**
         * A text that the screen shows and that is no control's own label or field's value: the label of a text element,
         * a row's texts (also a clickable row's, whose line is [ScreenLine.interactive]), an OCR box.
         */
        TEXT,

        /** An editable field's value. */
        VALUE,

        /** The own label of a clickable element that is not a field, such as a key, a button or a picker's cell. */
        CONTROL,

        /**
         * A text that the screen does not show as content: a field's name (its description, or its hint, which an empty
         * field shows but which holds no value), a suggested name, a state description, or a copy of a box that OCR read
         * twice.
         */
        ASIDE,
    }

    override fun toString(): String = "ScreenLine(parts=${parts.size}, visualLine=$visualLine)"
}
