package dev.kestrel.agent.observe

import dev.kestrel.agent.loop.Changes
import dev.kestrel.agent.loop.Outcome
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.UiAutomatorDump
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One UI 5.1's shade and Quick Settings on the A71 (plan 9C, Task 19), recorded on 20 December 2026 through
 * `scripts\screen.ps1` with `scripts\lib\fixtures\systemui-a71.json`: every text dropped, each notification row kept only
 * as its opaque node. One UI's tiles have no view ID of their own; they are the outermost clickable elements of the tile
 * groups `tile_page` and `quick_qs_panel`.
 */
class SystemUiPartsTest {
    private val parts = SystemUiParts.DEFAULT

    // Replayed through the snapshot's own rules, which keep only the elements that a live snapshot keeps (plan 9C, Task 19:
    // the A71's SystemUiFilterTest found no tile while the raw recording held the tile groups).
    private fun a71(name: String): ScreenSnapshot = UiAutomatorDump.snapshot(UiAutomatorDump.read("/dev/kestrel/agent/systemui/a71/$name.xml"))

    private fun tiles(snapshot: ScreenSnapshot) = snapshot.elements.indices.filter { parts.isTile(snapshot, it) }

    @Test
    fun quickSettingsTilesAreTheOutermostClickableElementsOfTheTilePage() {
        val qs = a71("quick-settings")
        val page = qs.elements.indexOfFirst { ScreenTree.idName(it.viewId) == "tile_page" }
        val onPage = qs.elements.indices.filter { qs.elements[it].parent == page && qs.elements[it].clickable }
        assertEquals(12, onPage.size)
        assertTrue(tiles(qs).containsAll(onPage))
        // A tile's clickable label inside it is part of the tile, not a tile of its own.
        val labels = qs.elements.indices.filter { ScreenTree.idName(qs.elements[it].viewId) == "label_group" }
        assertTrue(labels.isNotEmpty() && labels.none { parts.isTile(qs, it) })
        // The page itself, which is no clickable element, is no tile.
        assertFalse(parts.isTile(qs, page))
    }

    @Test
    fun theShadesNotificationsAreHiddenAndItsQuickTilesStay() {
        val shade = a71("shade")
        val rows = shade.elements.filter(parts::isNotification)
        assertEquals(3, rows.size)
        val quick = tiles(shade)
        // Six tiles, and Device control's and Media output's buttons, which stay as SystemUI's controls too.
        assertEquals(8, quick.size)
        assertTrue(quick.all { index -> ScreenTree.ancestors(shade, index).any { ScreenTree.idName(shade.elements[it].viewId) == "quick_qs_panel" } })
        val observation = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF, parts).build(ObservationInput(1, shade, "System UI"))
        assertTrue(observation.text, observation.text.contains("Notifications: hidden (3 showing; use list_notifications)"))
        assertNotNull(observation.table.byKey(shade.elements[quick.first()].key))
        assertNull(observation.table.byKey(rows.first().key))
    }

    // Plan 9C, Task 22: on the A71, a swipe that opened every Quick Settings tile from the shade's quick row "changed
    // nothing" and brought no progress, because the shade, a system window, never counted (spec 11.7), and the runs
    // switched to the versatile model. The tiles that the observation shows (D9) are what the run sees there.
    @Test
    fun openingTheQuickSettingsFromTheShadeIsAChangeAndSomethingNew() {
        // As on the A71: SystemUI's shade is a system window over the launcher's, whose tree it hides.
        fun overHome(snapshot: ScreenSnapshot): ScreenSnapshot {
            val shadeWindow = snapshot.windows.single()
            val home = WindowSummary(id = shadeWindow.id + 1, kind = WindowKind.APPLICATION, packageName = "com.sec.android.app.launcher", bounds = shadeWindow.bounds, layer = 0)
            return snapshot.copy(windows = listOf(shadeWindow.copy(kind = WindowKind.SYSTEM, layer = 10, active = false), home))
        }
        val shade = overHome(a71("shade"))
        val qs = overHome(a71("quick-settings"))
        val builder = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF, parts)
        val first = builder.build(ObservationInput(1, shade, "System UI"))
        val second = builder.build(ObservationInput(2, qs, "System UI", previous = first))

        assertNotNull(first.fingerprint)
        assertNotEquals(first.fingerprint, second.fingerprint)
        assertNotEquals(Outcome.NothingChanged, Changes.outcome(shade, qs, null))
    }
}
