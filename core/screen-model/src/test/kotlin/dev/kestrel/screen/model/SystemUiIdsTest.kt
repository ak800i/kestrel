package dev.kestrel.screen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SystemUI's tiles, panels and the shade's area for a stroke (plan 9B's fix round 2). */
class SystemUiIdsTest {
    private val ids = SystemUiIds(tileIds = setOf("tile_label"), notificationIds = setOf("expandableNotificationRow"))

    private fun element(index: Int, window: Int, top: Int, id: String? = null, parent: Int? = null, height: Int = 200) = ScreenElement(
        key = "k$index",
        windowId = window,
        parent = parent,
        packageName = SystemUiIds.PACKAGE,
        className = "android.widget.TextView",
        viewId = id?.let { "${SystemUiIds.PACKAGE}:id/$it" },
        label = id,
        bounds = IntRect(40, top, 1040, top + height),
    )

    private fun window(id: Int, bounds: IntRect, focused: Boolean) =
        WindowSummary(id, WindowKind.SYSTEM, SystemUiIds.PACKAGE, null, bounds, layer = 3, active = focused, focused = focused)

    private val full = IntRect(0, 0, 1080, 2400)

    // Android 13's shade, partly open: two tiles, each known by the label inside it, and a notification below them.
    private val shade = ScreenSnapshot(
        0,
        listOf(window(9, full, focused = true), window(4, IntRect(0, 0, 1080, 120), focused = false)),
        listOf(
            element(0, 9, 525),
            element(1, 9, 560, "tile_label", parent = 0, height = 50),
            element(2, 9, 760),
            element(3, 9, 790, "tile_label", parent = 2, height = 50),
            element(4, 9, 1300, "expandableNotificationRow"),
            element(5, 4, 20, "clock", height = 80),
        ),
    )

    @Test
    fun aTileIsKnownByItsOwnPartOrThePartInsideIt() {
        assertEquals(setOf(0, 1, 2, 3), ids.tiles(shade))
    }

    @Test
    fun aStrokeAcrossTheOpenShadeGoesAcrossItsTiles() {
        assertEquals(IntRect(40, 525, 1040, 960), ids.quickSettingsArea(shade))
        assertNull(ids.quickSettingsArea(ScreenSnapshot(0, listOf(window(4, IntRect(0, 0, 1080, 120), focused = false)), listOf(element(0, 4, 20, "clock")))))
    }

    @Test
    fun aFocusedSystemUiWindowWithoutTilesOrNotificationsIsAPanel() {
        val panel = ScreenSnapshot(
            0,
            listOf(window(17, full, focused = true), window(4, IntRect(0, 0, 1080, 120), focused = false)),
            listOf(element(0, 17, 470, "internet_dialog_title"), element(1, 17, 980, "wifi_toggle"), element(2, 4, 20, "clock")),
        )

        assertEquals(setOf(17), ids.panels(panel))
        assertEquals(emptySet<Int>(), ids.panels(shade))
    }
}
