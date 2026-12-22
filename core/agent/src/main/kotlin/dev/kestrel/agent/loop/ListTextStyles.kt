package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.port.Capture
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import kotlin.math.abs

/** Read formatting locally. Report what is drawn, not what a particular app uses the formatting to mean. */
internal object ListTextStyles {
    suspend fun read(run: TaskRun, snapshot: ScreenSnapshot, list: Int, table: ObservationTable): Map<Int, String> {
        val front = ScreenTree.frontWindow(snapshot) ?: return emptyMap()
        val app = front.packageName ?: return emptyMap()
        if (!run.frontCheck.capturable(snapshot) || snapshot.elements[list].windowId != front.id) return emptyMap()
        if (!run.recalled(false) { run.ports.screenshots.approved(app, run.ports.model.model.providerId) }) return emptyMap()
        return run.advisory("list formatting", emptyMap()) {
            val capture = run.ports.eyes.capture() as? Capture.Captured ?: return@advisory emptyMap()
            capture.image.use {
                val now = run.ports.screen.snapshot()
                if (now?.windows != snapshot.windows || now.elements != snapshot.elements) return@advisory emptyMap()
                styles(snapshot, list, table, capture)
            }
        }
    }

    private fun styles(snapshot: ScreenSnapshot, list: Int, table: ObservationTable, capture: Capture.Captured): Map<Int, String> {
        val elements = snapshot.elements
        val parents = ScreenTree.ancestors(snapshot, list)
        val excluded = capture.blocked + table.redactedBounds + elements.filterIndexed { index, element ->
            // Floating controls can cover text within the same window.
            element.password || element.dataSensitive ||
                (element.clickable && index != list && index !in parents && list !in ScreenTree.ancestors(snapshot, index))
        }.map { it.bounds }
        val image = IntRect(0, 0, capture.image.width, capture.image.height)
        val result = mutableMapOf<Int, String>()
        for ((index, element) in elements.withIndex()) {
            if (element.text.isNullOrBlank() || element.editable || element.windowId != elements[list].windowId) continue
            val ancestors = ScreenTree.ancestors(snapshot, index)
            if (list !in ancestors) continue
            // A clickable row can own its title's line even though a child draws the title.
            val entry = (listOf(index) + ancestors.takeWhile { it != list }).firstNotNullOfOrNull { table.byKey(elements[it].key) } ?: continue
            val box = element.bounds
            if (entry.redacted || box.isEmpty || !elements[list].bounds.contains(box) || capture.appPixels.none { it.contains(box) }) continue
            if (excluded.any { it.intersect(box) != null }) continue
            val local = IntRect(box.left - capture.originX, box.top - capture.originY, box.right - capture.originX, box.bottom - capture.originY)
            if (!image.contains(local)) continue
            val pixels = capture.image.pixels(local) ?: continue
            val style = formatting(pixels, local.width) ?: continue
            result.putIfAbsent(entry.number, style)
        }
        return result
    }

    // Look for ink on a flat background. A strike spans the gaps between letters, with ink above and below it.
    private fun formatting(pixels: IntArray, width: Int): String? {
        val background = pixels.first()
        if (background != pixels[width - 1] || background != pixels.last()) return null
        var ink = 0
        var red = 0
        var first = width
        var last = -1
        var top = pixels.size
        var bottom = -1
        var longest = 0
        var strike = 0
        var length = 0
        for ((i, pixel) in pixels.withIndex()) {
            val x = i % width
            if (x == 0) length = 0
            if (pixel == background || contrast(pixel, background) < 48) {
                length = 0
                continue
            }
            ink++
            if (pixel.r - maxOf(pixel.g, pixel.b) >= 48) red++
            val y = i / width
            first = minOf(first, x)
            last = maxOf(last, x)
            top = minOf(top, y)
            bottom = y
            if (++length > longest) {
                longest = length
                strike = y
            }
        }
        if (ink == 0 || ink > pixels.size / 2) return null
        val margin = (bottom - top + 1) / 4
        val crossed = last - first > bottom - top && longest * 10 >= (last - first + 1) * 9 &&
            margin > 0 && strike in (top + margin)..(bottom - margin)
        return when {
            crossed -> "strikethrough"
            red * 2 > ink -> "red text"
            else -> null
        }
    }

    private fun contrast(a: Int, b: Int) = maxOf(abs(a.r - b.r), abs(a.g - b.g), abs(a.b - b.b))

    private val Int.r get() = (this ushr 16) and 255
    private val Int.g get() = (this ushr 8) and 255
    private val Int.b get() = this and 255
}
