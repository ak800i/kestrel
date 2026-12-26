package dev.kestrel.agent.observe

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.WindowKind

/**
 * When the accessibility tree cannot show the screen (plan 9B, Task 10; Coati 3.3): one rule, which the vision parse and
 * `look_closer`'s OCR both read. In the app window in front, a screen is poor when fewer than half of at least
 * [MIN_ACTIONABLE] actionable elements carry a label, when a large element (at least 1/16 of the window) without children
 * has no text, or is a picture, a video or a surface whose description names it but never shows what it shows, or when a
 * web view has no children.
 */
object TreeQuality {
    /** A large element covers at least 1/[LARGE_SHARE] of the window (D20 of sub-project 5). */
    const val LARGE_SHARE = 16

    private const val MIN_ACTIONABLE = 4
    private const val LABELLED_SHARE = 0.5

    fun poor(snapshot: ScreenSnapshot): Boolean {
        val window = ScreenTree.frontWindow(snapshot)?.takeIf { it.kind == WindowKind.APPLICATION } ?: return false
        val elements = snapshot.elements
        val inside = elements.indices.filter { elements[it].windowId == window.id }
        val actionable = inside.filter { elements[it].isActionable }
        if (actionable.size >= MIN_ACTIONABLE && actionable.count { !elements[it].label.isNullOrBlank() } < actionable.size * LABELLED_SHARE) return true
        val parents = elements.mapNotNull { it.parent }.toSet()
        val large = area(window.bounds) / LARGE_SHARE
        return inside.any { index ->
            val element = elements[index]
            val leaf = index !in parents
            val web = element.className?.contains("WebView") == true
            val big = area(element.bounds) >= large
            leaf && ((big && (!subtreeText(snapshot, index) || picture(element))) || web)
        }
    }

    /**
     * The regions of [windowId] whose text the tree does not give (D20 of sub-project 5): actionable elements without a
     * label, and large elements (1/[LARGE_SHARE] of [area]) whose subtree has no text; never a password or data-sensitive one.
     */
    fun textless(snapshot: ScreenSnapshot, windowId: Int, area: IntRect): List<IntRect> {
        val elements = snapshot.elements
        val large = area(area) / LARGE_SHARE
        return elements.indices.filter { index ->
            val element = elements[index]
            if (element.windowId != windowId || element.password || element.dataSensitive) return@filter false
            (element.isActionable && element.label.isNullOrBlank()) || (area(element.bounds) >= large && !subtreeText(snapshot, index))
        }.map { elements[it].bounds }
    }

    // A view that draws a picture, a video or a canvas: its text or description names it and never shows what it shows.
    private fun picture(element: ScreenElement): Boolean = element.text.isNullOrBlank() && PICTURES.any { element.className?.endsWith(it) == true }

    private val PICTURES = listOf("ImageView", "VideoView", "SurfaceView", "TextureView")

    private fun subtreeText(snapshot: ScreenSnapshot, index: Int): Boolean = snapshot.elements.indices.any { other ->
        !snapshot.elements[other].label.isNullOrBlank() && (other == index || index in ScreenTree.ancestors(snapshot, other))
    }

    private fun area(bounds: IntRect): Long = bounds.width.toLong() * bounds.height
}
