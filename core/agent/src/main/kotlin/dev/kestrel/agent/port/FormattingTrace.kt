package dev.kestrel.agent.port

import kotlinx.serialization.Serializable

/**
 * The measurements behind one reading of a list's formatting (spec 11.6), which only a debug build's record of a benchmark
 * command keeps ([RequestRecorder.traced]): counts and coordinates, never a pixel and never a text. [step] is the run's step
 * when the screen was read, [list] the list's bounds on the screen, [capture] how the capture went, [millis] the time from
 * the start of the reading to the end of the capture, and [boxes] each text that the reading chose or left out.
 */
@Serializable
data class FormattingTrace(
    val step: Int,
    val list: List<Int>,
    val capture: String,
    val millis: Long,
    val boxes: List<BoxTrace>,
) {
    // How the capture went: not taken, refused, its screen changed before the reading, or read.
    companion object {
        const val NOT_TAKEN = "not-taken"
        const val REFUSED = "refused"
        const val CHANGED = "changed"
        const val READ = "read"
    }
}

/**
 * One text of the list: its element's index, its observation entry's number, its bounds on the screen, and [outcome], why
 * it was left out or what its pixels gave ([InkTrace.decision]); [ink] is the reading's measurements when it was read.
 */
@Serializable
data class BoxTrace(val element: Int, val entry: Int?, val bounds: List<Int>, val outcome: String, val ink: InkTrace? = null) {
    companion object {
        const val NO_ENTRY = "no-entry"
        const val EMPTY = "empty"
        const val OUTSIDE_LIST = "outside-list"
        const val COVERED = "covered"
        const val BLOCKED = "blocked"
        const val OUTSIDE_APP = "outside-app"
        const val OUTSIDE_IMAGE = "outside-image"
        const val READ = "read"
    }
}

/**
 * The measurements of one text box's pixels: its size, the uniform lines left out along its top, bottom, left and right
 * edges ([edges], null when none, after which the other coordinates count), the share of its border near the background's
 * colour in per mille ([flatBorder]), its ink pixels, the strong ink of its glyphs and how much of that is red, the columns of its glyphs
 * ([text], first and last), each line of text, and the [decision]: the marks that it saw, or why it gave no answer.
 */
@Serializable
data class InkTrace(
    val width: Int,
    val height: Int,
    val edges: List<Int>? = null,
    val flatBorder: Int? = null,
    val ink: Int? = null,
    val strong: Int? = null,
    val red: Int? = null,
    val text: List<Int>? = null,
    val lines: List<LineTrace> = emptyList(),
    val decision: String = "",
)

/**
 * One line of text in a box: its rows ([top] to [bottom]) and its ink's columns ([left] to [right]); the rows that a strike
 * must cross ([middle], first and last, the margin test) and its thickest run of rows ([thickest]); the longest horizontal
 * run of ink within the span and its row; per row of the line, the ink pixels within the span ([rowInk]) and the pixels of
 * weaker contrast, between half the ink's threshold and it ([rowFaint]); whether a strike crossed it, null when the line is
 * too short to say; and whether it runs into the box's top or bottom edge ([cut]), which leaves it unread.
 */
@Serializable
data class LineTrace(
    val top: Int,
    val bottom: Int,
    val left: Int,
    val right: Int,
    val middle: List<Int>,
    val thickest: Int,
    val longest: Int,
    val longestRow: Int,
    val rowInk: List<Int>,
    val rowFaint: List<Int>,
    val crossed: Boolean?,
    val cut: Boolean,
)
