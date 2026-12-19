package dev.kestrel.agent.observe

import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.SystemUiIds

/**
 * Which parts of SystemUI's windows an observation may show (design D9 of sub-project 5): a Quick Settings tile (its
 * label and state) stays, a notification (a heads-up or a row of the shade) becomes one count in the header line
 * "Notifications: hidden (…)", a panel's controls stay as an app's do (plan 9B's fix round 2), and everything else of
 * SystemUI, the status bar's notification icons included, is dropped. The lists are data, [SystemUiIds] from the resource `systemui-parts.json`.
 */
class SystemUiParts(private val ids: SystemUiIds) {
    fun isTile(element: ScreenElement): Boolean = ids.isTilePart(element)

    fun isNotification(element: ScreenElement): Boolean = ids.isNotification(element)

    /** The indices of [snapshot]'s tiles, as [SystemUiIds.tiles] finds them. */
    fun tiles(snapshot: ScreenSnapshot): Set<Int> = ids.tiles(snapshot)

    /** SystemUI's panels, whose controls an observation shows as an app's ([SystemUiIds.panels]). */
    fun panels(snapshot: ScreenSnapshot): Set<Int> = ids.panels(snapshot)

    override fun toString(): String = "SystemUiParts($ids)"

    companion object {
        /** The parts of every source in [json], as [SystemUiIds.parse] merges them. */
        fun parse(json: String): SystemUiParts = SystemUiParts(SystemUiIds.parse(json))

        val DEFAULT: SystemUiParts by lazy { SystemUiParts(SystemUiIds.DEFAULT) }
    }
}
