package dev.kestrel.agent.observe

import dev.kestrel.agent.loop.Escalate
import dev.kestrel.agent.loop.Escalation
import dev.kestrel.agent.loop.Outcome
import dev.kestrel.agent.loop.Progress
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 11.7's fingerprint of an observation, which tells what a run has seen (plan 9A, Task 7, behaviour 1). */
class FingerprintTest {
    private val builder = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF)

    private fun alarms(vararg times: String): ScreenSnapshot = ScreenBuilder.screen("com.google.android.deskclock") {
        text("Alarm", 100, viewId = "toolbar_title")
        val list = list("Alarms", 300, 1800, viewId = "alarms")
        times.forEachIndexed { index, time -> text(time, 320 + index * ScreenBuilder.ROW, parent = list) }
        button("Add alarm", 2000)
    }

    private fun observe(step: Int, snapshot: ScreenSnapshot, previous: Observation? = null, last: String? = null): Observation =
        builder.build(ObservationInput(step, snapshot, "Clock", last = last, previous = previous))

    @Test
    fun theSameScreenSeenAgainHasTheSameFingerprintWhateverItsNumberMarksAndLastLine() {
        val first = observe(1, alarms("7:00", "8:30"))
        val elsewhere = observe(2, ScreenBuilder.screen("com.google.android.deskclock") { text("Timer", 100, viewId = "toolbar_title") }, first)
        val again = observe(7, alarms("7:00", "8:30"), elsewhere, last = "tapped \"Alarm\" (TextView) → another screen")

        assertNotEquals(first.text, again.text)
        assertEquals(first.fingerprint, again.fingerprint)
        assertNotEquals(first.fingerprint, elsewhere.fingerprint)
    }

    @Test
    fun oneDigitChangedInsideALabelGivesAnotherFingerprint() {
        val before = observe(1, alarms("7:00", "8:30"))

        assertNotEquals(before.fingerprint, observe(2, alarms("7:30", "8:30"), before).fingerprint)
    }

    @Test
    fun aNotificationThatArrivesLeavesTheScreensFingerprintAsItWas() {
        // Plan 9A, Task 7's amendment (note c): the count of the notifications that SystemUI shows is Android's report
        // beside the screen, which changes by itself while the app's screen stays the same.
        val parts = SystemUiParts.parse("""{"sources": {"test": {"notificationClasses": ["android.widget.FrameLayout"]}}}""")
        val builder = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF, parts)

        fun chats(notifications: Int): ScreenSnapshot {
            val tree = TestTree()
            tree.add(200, "Chats")
            tree.window(5, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 400), kind = WindowKind.SYSTEM)
            repeat(notifications) { tree.add(20 + it * 120, className = "android.widget.FrameLayout", clickable = true, window = 5) }
            return tree.snapshot()
        }
        val quiet = builder.build(ObservationInput(1, chats(0), "Chat"))
        val one = builder.build(ObservationInput(2, chats(1), "Chat", previous = quiet))
        val two = builder.build(ObservationInput(3, chats(2), "Chat", previous = one))

        assertEquals(listOf(0, 1, 2), listOf(quiet, one, two).map { it.notifications })
        assertEquals(1, listOf(quiet, one, two).map { it.fingerprint }.toSet().size)
    }

    @Test
    fun onlyApplicationWindowsContributeEvenWhenTheShadeChangesTheRenderedRows() {
        fun screen(sliders: Int, appValue: Int = 40): Observation {
            val tree = TestTree(title = "Display")
            tree.add(600, description = "Brightness", slider = true, sliderPercent = appValue, focused = true)
            if (sliders > 0) {
                tree.window(5, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 400), kind = WindowKind.SYSTEM, active = true)
                repeat(sliders) { tree.add(20, description = "Brightness", slider = true, sliderPercent = it % 100, window = 5) }
                tree.window(3, "com.example.overlay", IntRect(0, 0, 1080, 60), kind = WindowKind.OTHER)
                tree.add(10, "7:30", window = 3)
            }
            return observe(1, tree.snapshot())
        }
        val quiet = screen(0)
        val one = screen(1)
        val crowded = screen(400)
        assertTrue(one.table.size > quiet.table.size)
        assertTrue("more elements;" in crowded.text)
        assertEquals(quiet.fingerprint, one.fingerprint)
        assertEquals(quiet.fingerprint, crowded.fingerprint)
        assertFalse(Progress(quiet.fingerprint).record("tap", Outcome.ChangedElsewhere, crowded.fingerprint))
        assertNotEquals(quiet.fingerprint, screen(1, appValue = 41).fingerprint)
    }

    @Test
    fun onlyOcrOverTheAppCountsAndSystemUiWithoutAnAppIsNotANewScreen() {
        val tree = TestTree().apply {
            window(2, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 200), kind = WindowKind.SYSTEM)
        }
        fun ocr(y: Int, text: String) = OcrLine(text, IntRect(100, y, 300, y + 40), 1.0)
        fun read(status: String, app: String) = builder.build(
            ObservationInput(1, tree.snapshot(), "Reader", ocr = listOf(ocr(10, status), ocr(500, app))),
        )
        val first = read("7:00", "7:00")
        val tick = read("7:01", "7:00")
        assertNotEquals(first.text, tick.text)
        assertEquals(first.fingerprint, tick.fingerprint)
        assertNotEquals(first.fingerprint, read("7:01", "7:01").fingerprint)
        val shadeOnly = TestTree().apply {
            window(2, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 2400), kind = WindowKind.SYSTEM, active = true)
            add(100, description = "Brightness", slider = true, window = 2)
        }
        assertNull(observe(2, shadeOnly.snapshot()).fingerprint)
    }

    @Test
    fun aSystemUiActivityThatATapOpensIsANewScreenThoughItsShadeIsNot() {
        // The path of the dry task brightness on kestrel-api37b (plan 9A, Task 7's amendment, note d): Settings' "Brightness
        // level" opens SystemUI's brightness dialog, an activity, whose application window is then the only one in front,
        // beside SystemUI's status and navigation bars. Two waits show it unchanged, and the slider moves.
        fun bars(tree: TestTree) {
            tree.window(7, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 120), kind = WindowKind.SYSTEM)
            tree.window(8, SystemUiIds.PACKAGE, IntRect(0, 2280, 1080, 2400), kind = WindowKind.SYSTEM)
        }
        val launcher = TestTree("com.google.android.apps.nexuslauncher").apply { add(400, "Settings", clickable = true); bars(this) }
        val display = TestTree("com.android.settings", "Display").apply {
            add(400, "Brightness level", clickable = true)
            add(600, "Dark theme", clickable = true)
            bars(this)
        }
        val dialog = TestTree(SystemUiIds.PACKAGE).apply {
            add(300, description = "Display brightness", slider = true, sliderPercent = 40)
            bars(this)
        }
        val home = observe(1, launcher.snapshot())
        val settings = observe(2, display.snapshot(), home)
        val opened = observe(3, dialog.snapshot(), settings)
        val waited = observe(4, dialog.snapshot(), opened)

        assertNotNull(opened.fingerprint)
        assertNotEquals(settings.fingerprint, opened.fingerprint)
        assertEquals(opened.fingerprint, waited.fingerprint)
        val progress = Progress(home.fingerprint)
        val escalation = Escalation(ScriptedModel.INFO)
        val made = listOf(
            progress.record(Tools.OPEN_SETTINGS, Outcome.AnotherScreen(null), settings.fingerprint),
            progress.record(Tools.TAP, Outcome.AnotherScreen(null), opened.fingerprint),
            progress.record(Tools.WAIT, Outcome.NothingChanged, waited.fingerprint),
            progress.record(Tools.WAIT, Outcome.NothingChanged, waited.fingerprint),
        )
        assertEquals(listOf(true, true, false, false), made)
        assertEquals(Escalate.NOTHING, escalation.afterStep(progress, afterStep = 4))
    }

    @Test
    fun anEmptyAppTreeBehindAnOpaqueShadeIsNotEvidenceOfANewEmptyAppScreen() {
        val tree = TestTree(title = "Inbox")
        val inbox = observe(1, tree.snapshot())
        tree.window(2, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 2400), WindowKind.SYSTEM, active = true)
        val shade = observe(2, tree.snapshot())
        assertNull(shade.fingerprint)
        val progress = Progress(inbox.fingerprint)
        assertFalse(progress.record("tap", Outcome.AnotherScreen(null), shade.fingerprint))
        assertFalse(progress.record("back", Outcome.AnotherScreen(null), inbox.fingerprint))
    }

    @Test
    fun theAppItsTitleAndItsRowsCountEvenWhenTheyLookLikeSystemReports() {
        fun fingerprint(
            pkg: String = "com.example.clock",
            title: String = "Alarm",
            label: String = "Notifications: [2] at 7:00",
            scroll: ElementAction = ElementAction.SCROLL_DOWN,
            checked: Boolean = true,
            ime: Boolean = false,
        ): String? {
            val tree = TestTree(pkg, title)
            tree.add(750, label, checkable = true, checked = checked)
            tree.add(1000, "Alarms", scrollable = true, actions = setOf(scroll))
            if (ime) tree.window(2, "com.example.keyboard", IntRect(0, 1600, 1080, 2400), WindowKind.INPUT_METHOD)
            return observe(1, tree.snapshot()).fingerprint
        }
        val first = fingerprint()
        assertEquals(first, fingerprint(ime = true))
        val others = listOf(
            fingerprint(pkg = "com.example.calendar"), fingerprint(title = "Bedtime"), fingerprint(label = "Notifications: [3] at 7:00"),
            fingerprint(label = "Notifications: [2] at 7:30"), fingerprint(scroll = ElementAction.SCROLL_UP), fingerprint(checked = false),
        )
        assertEquals(others.size + 1, (others + first).toSet().size)
    }
}
