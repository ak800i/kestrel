package dev.kestrel.agent.observe

import dev.kestrel.agent.port.OcrLine
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ReadingOrder
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree

/**
 * The order of the lines in which the redactor's one pass reads a screen (spec 12.6): the one reading order of everything
 * that shows text ([ReadingOrder]), window by window, as visual lines: each window's element lines ([windowOrders], by
 * the windows' order, with [front] the index of the front window), and the front window's together with the [ocr] lines,
 * those that the observation leaves out but a screenshot shows included. Elements follow the rule as OCR boxes do,
 * because an app may draw a card's groups or a code's digits as separate elements whose tops differ by a few pixels, and
 * a tall element beside a list must not pull its rows into one line; and an element and an OCR box may split one secret,
 * so they are read in one sequence, whatever order the observation shows them in.
 *
 * For each line of the pass it gives its visual line, the row that holds an element's line ([rows]: the clickable elements
 * that took their descendants' texts), which is its context for the codes' keywords, whether an OCR line continues the
 * line before it as the next line of a wrapped paragraph ([ReadingOrder.continues]), and whether a line stands right
 * after the line before it on the same visual line ([ReadingOrder.adjacent]).
 */
internal class ScreenPass(
    private val snapshot: ScreenSnapshot,
    windowOrders: List<List<Int>>,
    front: Int,
    ocr: List<OcrLine>,
    private val rows: Set<Int>,
) {
    /**
     * A line of the pass: an element's line ([element], its index in the snapshot) or an OCR line ([ocr], its index), with
     * its [bounds], which give its place in the reading order, and the box of its text ([textBounds]), which the gap rule
     * measures: an OCR box, or an element's text box ([dev.kestrel.screen.model.ScreenElement.textBounds]), and its own
     * box when the app gives no text box and for a field, which the snapshot never asks for one.
     */
    class Source(val element: Int?, val ocr: Int?, val bounds: IntRect, val textBounds: IntRect = bounds)

    val sources: List<Source>

    /** How many visual lines the pass's lines stand on, numbered from 0. */
    val visualLineCount: Int
    private val visualLines: IntArray
    private val elementLines = HashMap<Int, Int>()
    private val ocrLines = IntArray(ocr.size)

    init {
        val ocrSources = ocr.mapIndexed { index, line -> Source(null, index, line.bounds) }
        val groups = windowOrders.mapIndexed { window, order ->
            order.map { index ->
                val element = snapshot.elements[index]
                Source(index, null, element.bounds, element.textBounds ?: element.bounds)
            } + if (window == front) ocrSources else emptyList()
        } + listOfNotNull(ocrSources.takeIf { front < 0 })
        val lines = groups.flatMap { group -> ReadingOrder.lines(group) { it.bounds } }
        sources = lines.flatten()
        visualLineCount = lines.size
        visualLines = IntArray(sources.size)
        var position = 0
        for ((visualLine, line) in lines.withIndex()) {
            for (source in line) {
                visualLines[position] = visualLine
                if (source.element != null) elementLines[source.element] = position else ocrLines[source.ocr!!] = position
                position++
            }
        }
    }

    fun visualLine(position: Int): Int = visualLines[position]

    /** The pass's line of the element at [index] of the snapshot. */
    fun elementLine(index: Int): Int = elementLines.getValue(index)

    /** The pass's line of the OCR line at [index]. */
    fun ocrLine(index: Int): Int = ocrLines[index]

    /** The lines whose keywords count for the codes of the line at [position]: the row that holds its element. */
    fun context(position: Int): List<Int> {
        val element = sources[position].element ?: return emptyList()
        val row = ScreenTree.ancestors(snapshot, element).firstOrNull { it in rows && it in elementLines } ?: return emptyList()
        return listOf(elementLines.getValue(row))
    }

    /** Whether the OCR line at [position] continues the OCR line before it as the next line of a wrapped paragraph. */
    fun continues(position: Int): Boolean {
        val source = sources[position]
        val previous = sources.getOrNull(position - 1) ?: return false
        return source.ocr != null && previous.ocr != null && ReadingOrder.continues(previous.bounds, source.bounds)
    }

    /**
     * Whether the line at [position] stands right after the line before it on the same visual line, by their texts'
     * boxes ([ReadingOrder.adjacent]).
     */
    fun adjacent(position: Int): Boolean {
        val previous = sources.getOrNull(position - 1) ?: return false
        return visualLines[position - 1] == visualLines[position] && ReadingOrder.adjacent(previous.textBounds, sources[position].textBounds)
    }

    override fun toString(): String = "ScreenPass(lines=${sources.size})"
}
