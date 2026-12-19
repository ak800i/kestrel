package dev.kestrel.screen.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * How Kestrel recognises SystemUI's parts on each device: SystemUI's package, and the view IDs and classes of the
 * resource `systemui-parts.json`, one entry per source (the AOSP defaults, plan 5B's emulator entries, the controller's
 * entries for the A71), which [parse] merges. A Quick Settings tile and a notification row are recognised by their
 * element's ID or class (the observation's `SystemUiParts` in `:core:agent`), and the window of the notification shade
 * and Quick Settings by the view ID of its root (`ShadeWindows` in `:core:screen`), because on kestrel-api37b the power
 * menu covers the display as the shade does. View IDs are matched by their name after `:id/` ([ScreenTree.idName]).
 */
class SystemUiIds(
    val tileIds: Set<String> = emptySet(),
    val tileClasses: Set<String> = emptySet(),
    val notificationIds: Set<String> = emptySet(),
    val notificationClasses: Set<String> = emptySet(),
    val shadeRootIds: Set<String> = emptySet(),
) {
    /** Whether [viewId], the view ID of a SystemUI window's root, names the shade's window. */
    fun isShadeRoot(viewId: String?): Boolean = ScreenTree.idName(viewId) in shadeRootIds

    /** Whether [element] is a part of a Quick Settings tile by its own view ID or class. */
    fun isTilePart(element: ScreenElement): Boolean = matches(element, tileIds, tileClasses)

    /** Whether [element] is a notification (a heads-up or a row of the shade) by its own view ID or class. */
    fun isNotification(element: ScreenElement): Boolean = matches(element, notificationIds, notificationClasses)

    /**
     * The indices of [snapshot]'s Quick Settings tiles: each element that is a tile's part by its view ID or class, and each
     * element that holds one, because Android 13's SystemUI gives a tile no view ID and only its labels one (plan 9B).
     */
    fun tiles(snapshot: ScreenSnapshot): Set<Int> {
        val elements = snapshot.elements
        val holders = elements.mapNotNull { element -> element.parent.takeIf { isTilePart(element) } }.toSet()
        return elements.indices.filter { isTilePart(elements[it]) || it in holders }.toSet()
    }

    /**
     * SystemUI's panels in [snapshot], by their window IDs (plan 9B's fix round 2): a window of SystemUI that has the focus
     * and holds no tile and no notification, such as the Internet panel that Android 13's Internet tile opens or a
     * Bluetooth or media panel. The status bar and the navigation bar never have the focus, and the shade holds its tiles
     * or its notifications, so neither is a panel.
     */
    fun panels(snapshot: ScreenSnapshot): Set<Int> {
        val tiles = tiles(snapshot)
        val parted = snapshot.elements.withIndex().filter { (index, element) -> index in tiles || isNotification(element) }.map { it.value.windowId }.toSet()
        return snapshot.windows.filter { it.packageName == PACKAGE && (it.focused || it.active) && it.id !in parted }.map { it.id }.toSet()
    }

    /**
     * Where a stroke without a target goes while the shade is open (plan 9B's fix round 2): across its tiles, in the SystemUI
     * window with the focus, the one part of the shade where a downward stroke opens all of Quick Settings and its
     * brightness; null when no such window shows a tile.
     */
    fun quickSettingsArea(snapshot: ScreenSnapshot): IntRect? {
        val shade = snapshot.windows.filter { it.packageName == PACKAGE && (it.focused || it.active) }.map { it.id }.toSet()
        val bounds = tiles(snapshot).map { snapshot.elements[it] }.filter { it.windowId in shade }.map { it.bounds }
        if (bounds.isEmpty()) return null
        return IntRect(bounds.minOf { it.left }, bounds.minOf { it.top }, bounds.maxOf { it.right }, bounds.maxOf { it.bottom })
    }

    private fun matches(element: ScreenElement, idNames: Set<String>, classes: Set<String>): Boolean =
        ScreenTree.idName(element.viewId) in idNames || (element.className != null && element.className in classes)

    override fun toString(): String =
        "SystemUiIds(tileIds=${tileIds.size}, tileClasses=${tileClasses.size}, notificationIds=${notificationIds.size}, " +
            "notificationClasses=${notificationClasses.size}, shadeRootIds=${shadeRootIds.size})"

    companion object {
        /** SystemUI's package, the one name of it in Kestrel's code. */
        const val PACKAGE = "com.android.systemui"

        /** The union of every source in `{"sources": {"<name>": {"tileIds": […], …}}}`; unknown keys are ignored. */
        fun parse(json: String): SystemUiIds {
            val sources = Json.parseToJsonElement(json).let { it as JsonObject }["sources"] as? JsonObject ?: JsonObject(emptyMap())
            fun all(name: String): Set<String> = sources.values.flatMap { source ->
                ((source as? JsonObject)?.get(name) as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
            }.toSet()
            return SystemUiIds(all("tileIds"), all("tileClasses"), all("notificationIds"), all("notificationClasses"), all("shadeRootIds"))
        }

        val DEFAULT: SystemUiIds by lazy {
            val stream = SystemUiIds::class.java.getResourceAsStream("/systemui-parts.json") ?: error("systemui-parts.json is missing")
            parse(stream.bufferedReader().use { it.readText() })
        }
    }
}
