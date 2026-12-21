package dev.kestrel.agent.observe

import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.SystemUiIds

/**
 * Which parts of SystemUI's windows an observation may show (design D9 of sub-project 5): a Quick Settings tile (its
 * label and state) stays, a notification (a heads-up or a row of the shade) becomes one count in the header line
 * "Notifications: hidden (…)", and everything else of SystemUI, the status bar's notification icons included, is
 * dropped. The lists are data, [SystemUiIds] from the resource `systemui-parts.json`.
 */
class SystemUiParts(private val ids: SystemUiIds) {
    /**
     * Whether [snapshot]'s element at [index] is a tile: by its own ID or class, or, without one, as the outermost clickable
     * element inside a tile group ([SystemUiIds.tileGroupIds], One UI's `tile_page` and `quick_qs_panel`): no clickable
     * element lies between it and the group, so a tile's clickable label inside it is part of the tile.
     */
    fun isTile(snapshot: ScreenSnapshot, index: Int): Boolean {
        val element = snapshot.elements[index]
        if (matches(element, ids.tileIds, ids.tileClasses)) return true
        if (!element.clickable) return false
        for (ancestor in ScreenTree.ancestors(snapshot, index)) {
            val above = snapshot.elements[ancestor]
            if (ids.isTileGroup(above.viewId)) return true
            if (above.clickable) return false
        }
        return false
    }

    fun isNotification(element: ScreenElement): Boolean = matches(element, ids.notificationIds, ids.notificationClasses)

    private fun matches(element: ScreenElement, idNames: Set<String>, classes: Set<String>): Boolean =
        ScreenTree.idName(element.viewId) in idNames || (element.className != null && element.className in classes)

    override fun toString(): String = "SystemUiParts($ids)"

    companion object {
        /** The parts of every source in [json], as [SystemUiIds.parse] merges them. */
        fun parse(json: String): SystemUiParts = SystemUiParts(SystemUiIds.parse(json))

        val DEFAULT: SystemUiParts by lazy { SystemUiParts(SystemUiIds.DEFAULT) }
    }
}
