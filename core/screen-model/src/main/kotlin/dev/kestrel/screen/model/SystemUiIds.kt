package dev.kestrel.screen.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * How Kestrel recognises SystemUI's parts on each device: SystemUI's package, and the view IDs and classes of the
 * resource `systemui-parts.json`, one entry per source (the AOSP defaults, plan 5B's emulator entries, the controller's
 * entries for the A71), which [parse] merges. A Quick Settings tile and a notification row are recognised by their
 * element's ID or class, and a tile without an ID of its own (One UI's) as the outermost clickable element of a tile group
 * ([tileGroupIds]; the observation's `SystemUiParts` in `:core:agent`). The window of the notification shade and Quick
 * Settings is recognised by the view ID of its root, or, for a root without one (One UI's), of one of the root's direct
 * children ([shadePanelIds]; `ShadeWindows` in `:core:screen`), because on kestrel-api37b the power menu covers the
 * display as the shade does. View IDs are matched by their name after `:id/` ([ScreenTree.idName]).
 */
class SystemUiIds(
    val tileIds: Set<String> = emptySet(),
    val tileClasses: Set<String> = emptySet(),
    val notificationIds: Set<String> = emptySet(),
    val notificationClasses: Set<String> = emptySet(),
    val shadeRootIds: Set<String> = emptySet(),
    val tileGroupIds: Set<String> = emptySet(),
    val shadePanelIds: Set<String> = emptySet(),
) {
    /** Whether [viewId], the view ID of a SystemUI window's root, names the shade's window. */
    fun isShadeRoot(viewId: String?): Boolean = ScreenTree.idName(viewId) in shadeRootIds

    /** Whether [viewId], the view ID of a direct child of a SystemUI window's root, names the shade's window. */
    fun isShadePanel(viewId: String?): Boolean = ScreenTree.idName(viewId) in shadePanelIds

    /** Whether [viewId] names a group whose outermost clickable elements are tiles. */
    fun isTileGroup(viewId: String?): Boolean = ScreenTree.idName(viewId) in tileGroupIds

    override fun toString(): String =
        "SystemUiIds(tileIds=${tileIds.size}, tileClasses=${tileClasses.size}, notificationIds=${notificationIds.size}, " +
            "notificationClasses=${notificationClasses.size}, shadeRootIds=${shadeRootIds.size}, tileGroupIds=${tileGroupIds.size}, " +
            "shadePanelIds=${shadePanelIds.size})"

    companion object {
        /** SystemUI's package, the one name of it in Kestrel's code. */
        const val PACKAGE = "com.android.systemui"

        /** The union of every source in `{"sources": {"<name>": {"tileIds": […], …}}}`; unknown keys are ignored. */
        fun parse(json: String): SystemUiIds {
            val sources = Json.parseToJsonElement(json).let { it as JsonObject }["sources"] as? JsonObject ?: JsonObject(emptyMap())
            fun all(name: String): Set<String> = sources.values.flatMap { source ->
                ((source as? JsonObject)?.get(name) as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
            }.toSet()
            return SystemUiIds(
                all("tileIds"), all("tileClasses"), all("notificationIds"), all("notificationClasses"), all("shadeRootIds"), all("tileGroupIds"),
                all("shadePanelIds"),
            )
        }

        val DEFAULT: SystemUiIds by lazy {
            val stream = SystemUiIds::class.java.getResourceAsStream("/systemui-parts.json") ?: error("systemui-parts.json is missing")
            parse(stream.bufferedReader().use { it.readText() })
        }
    }
}
