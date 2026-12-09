package dev.kestrel.agent.observe

import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.SystemUiIds

/**
 * Which parts of SystemUI's windows an observation may show (design D9 of sub-project 5): a Quick Settings tile (its
 * label and state) stays, a notification (a heads-up or a row of the shade) becomes one count in the header line
 * "Notifications: hidden (…)", and everything else of SystemUI, the status bar's notification icons included, is
 * dropped. The lists are data, [SystemUiIds] from the resource `systemui-parts.json`.
 */
class SystemUiParts(private val ids: SystemUiIds) {
    fun isTile(element: ScreenElement): Boolean = matches(element, ids.tileIds, ids.tileClasses)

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
