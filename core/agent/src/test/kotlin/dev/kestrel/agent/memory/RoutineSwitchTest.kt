package dev.kestrel.agent.memory

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.model.ScreenSignature
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 11.9 (1.4.1): a replay presses a switch only when it does not show the state that the recorded tap led to. */
class RoutineSwitchTest {
    private val settings = AgentSettings(safety = SafetySettings(testMode = false), datamarking = false)
    private val fail = call("fail", null, null, null, "reason" to "The agent took over.")

    // Each kind of element that is on or off, as its screen shows it in either state, with the label that a tap names.
    private class Kind(val name: String, val label: String, val screen: (Boolean) -> ScreenSnapshot)

    private val switch = Kind("a switch", "Dark theme") { on -> ScreenBuilder.screen(SETTINGS) { switch("Dark theme", on, 400) } }
    private val row = Kind("a row with a switch in it", "Dark theme") { on ->
        ScreenBuilder.screen(SETTINGS) { checkbox(on, 420, namedRow(listOf("Dark theme"), 400, list("Display", 300, 2000)), "android.widget.Switch") }
    }

    // As Android 17's Display page shows its dark theme: the row opens a page, and its switch bears the row's name.
    private val named = Kind("a row's switch with the row's name", "Dark theme") { on ->
        ScreenBuilder.screen(SETTINGS) {
            val row = namedRow(listOf("Dark theme", if (on) "Will turn off at sunrise" else "Will turn on at sunset"), 400, list("Display", 300, 2000))
            checkbox(on, 420, row, "android.widget.Switch", label = "Dark theme")
        }
    }
    private val box = Kind("a check box", "Remember me") { on ->
        ScreenBuilder.screen(NOTES) { switch("Remember me", on, 400) }.let { it.copy(elements = it.elements.map { box -> box.copy(className = "android.widget.CheckBox") }) }
    }
    private val tile = Kind("a tile that is not checkable", "Bluetooth") { on ->
        ScreenBuilder.screen("com.android.systemui") {
            icon("Bluetooth,${if (on) "On" else "Off"},Button", 400, parent = group("tile_page", 300, 900))
        }
    }
    private val described = Kind("a control with a state description", "Shuffle") { on ->
        ScreenBuilder.screen(NOTES) { button("Shuffle", 400) }.let { it.copy(elements = it.elements.map { button -> button.copy(stateDescription = if (on) "On" else "Off") }) }
    }
    private val kinds = listOf(switch, row, named, box, tile, described)

    private fun Kind.element(on: Boolean) = screen(on).elements.run { firstOrNull { it.checkable && it.label == label } ?: first { it.label.orEmpty().startsWith(label) } }

    private fun Kind.step(from: Boolean, to: Boolean?, after: ScreenSnapshot = screen(!from)) = element(from).let {
        RoutineStep(
            Tools.TAP, key = it.key, label = "\"${it.label}\"", className = it.className, packageName = it.packageName,
            before = ScreenSignature.of(screen(from)), after = ScreenSignature.of(after), switchedTo = to,
            arguments = buildJsonObject { put("target", 1); put("reason", "press it"); put("category", "reading") },
        )
    }

    private suspend fun replay(phrasing: String, step: RoutineStep, screen: ScreenSnapshot, next: ScreenSnapshot): Harness =
        Harness(screen, listOf(fail), settings).apply {
            guidance.routines = listOf(FakeGuidance.pinned(Routine("Switch", listOf(phrasing), emptyList(), listOf(step))))
            this.screen.on({ _, _ -> true }) { next }
            run(TaskRequest(Harness.ID, phrasing, emptySet()))
        }

    private fun Harness.outcome() = guidance.uses.recorded.single().routine!!.outcome

    @Test
    fun onlyTheTogglePhrasingOfTheUpgradeTestCanReplayTheOldCheckBox() {
        val open = RoutineStep(Tools.OPEN_APP, arguments = buildJsonObject { put("name", "Kestrel fixtures") })
        val steps = listOf(open, box.step(from = false, to = null))
        val phrases = checkNotNull(javaClass.getResourceAsStream("/upgrade-routine.txt")).bufferedReader().use { it.readLines() }
        assertTrue(RoutineRequest.carriedOut(steps, phrases.first()))
        for (phrase in phrases.drop(1)) assertEquals(phrase, false, RoutineRequest.carriedOut(steps, phrase))
    }

    @Test
    fun aSwitchIsPressedOnlyWhenItDoesNotShowTheStateYet() = runTest {
        for (kind in kinds) {
            for (to in listOf(true, false)) {
                val asked = "turn ${if (to) "on" else "off"} ${kind.label}"
                val step = kind.step(from = !to, to = to)

                val needed = replay(asked, step, kind.screen(!to), kind.screen(to))
                assertEquals("${kind.name}, $asked", 1, needed.screen.actions.size)
                assertEquals("${kind.name}, $asked", ReplayOutcome.Replayed, needed.outcome())

                val held = replay(asked, step, kind.screen(to), kind.screen(!to))
                assertTrue("${kind.name}, $asked, already", held.screen.actions.isEmpty())
                assertEquals("${kind.name}, $asked, already", ReplayOutcome.Replayed, held.outcome())
                assertEquals(EndReason.FINISHED, held.reports.single().end)
                assertTrue(held.model.requests.isEmpty())
            }
        }
    }

    @Test
    fun aRoutineWithoutTheStateOfItsSwitchGoesToTheAgent() = runTest {
        for (kind in kinds) {
            val old = replay("turn on ${kind.label}", kind.step(from = false, to = null), kind.screen(false), kind.screen(true))
            assertTrue(kind.name, old.screen.actions.isEmpty())
            assertEquals(kind.name, ReplayOutcome.NotCounted, old.outcome())
            assertEquals(kind.name, 1, old.model.requests.size)
        }
    }

    @Test
    fun aRequestToToggleAlwaysPresses() = runTest {
        for (kind in kinds) {
            for (now in listOf(true, false)) {
                for (recorded in listOf(true, null)) {
                    val toggled = replay("toggle ${kind.label}", kind.step(from = false, to = recorded), kind.screen(now), kind.screen(!now))
                    assertEquals("${kind.name}, $now, $recorded", 1, toggled.screen.actions.size)
                    assertEquals(ReplayOutcome.Replayed, toggled.outcome())
                }
            }
        }
    }

    @Test
    fun aSwitchThatStaysAsItWasFailsTheStep() = runTest {
        for (kind in kinds) {
            val stuck = replay("turn on ${kind.label}", kind.step(from = false, to = true), kind.screen(false), kind.screen(false))
            assertEquals(kind.name, ReplayOutcome.FailedAtOwnStep(1), stuck.outcome())
            assertTrue(stuck.requestText(0), stuck.requestText(0).contains("the switch did not show the asked state after it"))
        }
    }

    // A radio takes a moment: the screen right after the tap still shows the old state.
    @Test
    fun aSwitchThatTurnsLateIsLookedAtAgain() = runTest {
        var reads = 0
        val harness = Harness(tile.screen(false), listOf(fail), settings).apply {
            guidance.routines = listOf(FakeGuidance.pinned(Routine("Switch", listOf("turn on bluetooth"), emptyList(), listOf(tile.step(from = false, to = true)))))
            screen.onSnapshot = { if (screen.actions.isNotEmpty() && ++reads == 2) screen.current = tile.screen(true) }
            run(TaskRequest(Harness.ID, "Turn on Bluetooth", emptySet()))
        }
        assertEquals(ReplayOutcome.Replayed, harness.outcome())
    }

    // As when Settings starts its page again in dark mode: its window has no tree for about a second.
    @Test
    fun aScreenThatIsNotDrawnYetAfterTheTapIsReadAgain() = runTest {
        var reads = 0
        val drawn = switch.screen(true)
        val harness = Harness(switch.screen(false), listOf(fail), settings).apply {
            guidance.routines = listOf(FakeGuidance.pinned(Routine("Switch", listOf("turn on dark theme"), emptyList(), listOf(switch.step(from = false, to = true)))))
            screen.on({ _, _ -> true }) { drawn.copy(windows = drawn.windows.map { it.copy(packageName = null) }, elements = emptyList()) }
            screen.onSnapshot = { if (screen.actions.isNotEmpty() && ++reads == 2) screen.current = drawn }
            run(TaskRequest(Harness.ID, "Turn on dark theme", emptySet()))
        }
        assertEquals(ReplayOutcome.Replayed, harness.outcome())
    }

    // A chosen radio button stays chosen, so a press on it only closes its dialog again.
    @Test
    fun aRadioButtonIsLeftAloneWhenItIsChosenUnlessItsTapClosedTheDialog() = runTest {
        val radio = Kind("a radio button", "Dark") { on ->
            ScreenBuilder.screen(NOTES) { switch("Dark", on, 400) }.let { it.copy(elements = it.elements.map { button -> button.copy(className = "android.widget.RadioButton") }) }
        }
        val closed = ScreenBuilder.screen(NOTES) { text("Notes", 100, viewId = "title"); button("New", 900, viewId = "new") }

        assertTrue(replay("choose dark", radio.step(from = false, to = true), radio.screen(true), radio.screen(true)).screen.actions.isEmpty())
        val dialog = replay("choose dark", radio.step(from = false, to = true, after = closed), radio.screen(true), closed)
        assertEquals(1, dialog.screen.actions.size)
        assertEquals(ReplayOutcome.Replayed, dialog.outcome())
    }

    @Test
    fun aRowThatOpenedItsPageIsStillPressed() = runTest {
        val page = ScreenBuilder.screen(SETTINGS) { text("Schedule", 100, viewId = "title"); button("New", 900, viewId = "new") }
        val opened = replay("open dark theme", row.step(from = false, to = null, after = page), row.screen(true), page)
        assertEquals(1, opened.screen.actions.size)
        assertEquals(ReplayOutcome.Replayed, opened.outcome())
    }

    @Test
    fun aRequestForTheOtherStateIsNotCarriedOut() {
        val on = listOf(switch.step(from = false, to = true))
        for (said in listOf("turn on dark theme", "turn dark theme on", "enable dark theme please", "upali dark theme", "press dark theme", "toggle dark theme")) {
            assertTrue(said, RoutineRequest.carriedOut(on, said))
        }
        for (said in listOf("turn off dark theme", "disable dark theme", "ugasi dark theme", "turn on dark theme and off")) {
            assertEquals(said, false, RoutineRequest.carriedOut(on, said))
        }
        // An earlier version's step on a switch is known before the first step runs.
        val old = listOf(switch.step(from = false, to = null))
        assertEquals(false, RoutineRequest.carriedOut(old, "turn on dark theme"))
        assertTrue(RoutineRequest.carriedOut(old, "toggle dark theme"))
    }

    // The recording: the state that the tap led to, and none for a task whose switch did not tell it.
    @Test
    fun aTapOnASwitchIsRecordedWithTheStateThatItLedTo() = runTest {
        suspend fun recording(kind: Kind, from: Boolean, next: ScreenSnapshot, ends: Boolean = !from): Recording? {
            val label = kind.element(from).label!!
            val harness = Harness(
                kind.screen(from),
                listOf(
                    call("tap", label, null, null, "reason" to "press it", "category" to "reading"),
                    call("finish", null, null, null, "summary" to "It is set.", "evidence" to listOf(mapOf("target" to mapOf("label" to next.elements.last { it.label != null }.label), "checked" to ends))),
                ),
                settings,
            )
            harness.screen.on({ _, _ -> true }) { next }
            return harness.run("Set ${kind.label}").recording
        }
        for (kind in listOf(switch, box, tile, described)) {
            assertEquals(kind.name, listOf(true), recording(kind, false, kind.screen(true))?.steps?.map { it.switchedTo })
            assertEquals(kind.name, listOf(false), recording(kind, true, kind.screen(false))?.steps?.map { it.switchedTo })
        }
        assertEquals(row.name, listOf(true), recording(row, false, row.screen(true))?.steps?.map { it.switchedTo })
        assertNull("a switch that did not turn", recording(switch, false, switch.screen(false), ends = false))
    }

    private companion object {
        const val SETTINGS = "com.android.settings"
        const val NOTES = "com.example.notes"
    }
}
