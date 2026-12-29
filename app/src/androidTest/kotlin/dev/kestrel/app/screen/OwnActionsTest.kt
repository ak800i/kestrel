package dev.kestrel.app.screen

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.app.commands.TextFieldTests.awaitFocus
import dev.kestrel.app.commands.TextFieldTests.awaitKeyboard
import dev.kestrel.app.commands.TextFieldTests.awaitLine
import dev.kestrel.app.commands.TextFieldTests.field
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.screen.act.ActionMethod
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.act.ClipboardKind
import dev.kestrel.screen.act.OwnActions
import dev.kestrel.screen.act.PressDispatch
import dev.kestrel.screen.act.Touch
import dev.kestrel.screen.act.TouchBranch
import dev.kestrel.screen.act.TouchOrigin
import dev.kestrel.screen.act.TouchSource
import dev.kestrel.screen.model.ScreenElement
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Kestrel's own actions and the owner's finger (design D19 of sub-project 5): the probe of what Kestrel's actions look
 * like to the touch watcher on this device, and the rule that keeps Android's note of Kestrel's click from pausing a task
 * while the finger still does.
 */
@RunWith(AndroidJUnit4::class)
class OwnActionsTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val session get() = screen.session

    /** What reached the watcher within [PROBE_MILLIS] after one action of the probe returned, each with its delay. */
    private class Probe(val case: String, val touches: List<Pair<Touch, Long>>) {
        /** One line of numbers only, for logcat's tag KestrelProbe. */
        fun line(sdk: Int): String {
            val first = touches.firstOrNull()
            val touch = first?.first
            return "case=$case sdk=$sdk touches=${touches.size} device=${touch?.deviceId ?: "none"} source=${touch?.source ?: "none"} " +
                "tool=${touch?.toolType ?: "none"} flags=${touch?.flags?.let { "0x" + Integer.toHexString(it) } ?: "none"} delayMs=${first?.second ?: "none"}"
        }
    }

    private suspend fun probe(case: String, act: suspend () -> Unit): Probe = coroutineScope {
        val seen = Channel<Pair<Touch, Long>>(Channel.UNLIMITED)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { session.touches.collect { seen.send(it to SystemClock.uptimeMillis()) } }
        act()
        val returned = SystemClock.uptimeMillis()
        delay(PROBE_MILLIS)
        collector.cancel()
        seen.close()
        val touches = mutableListOf<Pair<Touch, Long>>()
        for ((touch, at) in seen) touches += touch to (at - returned)
        Probe(case, touches)
    }

    /** Performs [action] on the element's node through Kestrel's accessibility service, without OwnActions, and gives Android's answer. */
    private suspend fun perform(predicate: (ScreenElement) -> Boolean, action: Int, arguments: Bundle? = null): Boolean {
        val element = screen.awaitElement(predicate = predicate)
        val node = checkNotNull(session.snapshots.current().node(element.key))
        return withContext(Dispatchers.IO) { node.performAction(action, arguments) }
    }

    private fun id(name: String): (ScreenElement) -> Boolean = { it.viewId == "$FIXTURES:id/$name" }

    @Test
    fun probeRecordsWhatKestrelsActionsLookLikeToTheWatcher() = runBlocking {
        val probes = mutableListOf<Probe>()
        TestFinger(screen.automation).use { finger ->
            screen.open("ViewsActivity", "Views fixture")
            assertTrue(session.startTouchWatcher())
            screen.awaitInputWindow(WATCHER)
            probes += probe("click") { assertTrue(perform(id("send_button"), AccessibilityNodeInfo.ACTION_CLICK)) }
            probes += probe("long-click") { assertTrue(perform(id("send_button"), AccessibilityNodeInfo.ACTION_LONG_CLICK)) }
            val text = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "probe") }
            probes += probe("set-text") { perform(id("message_field"), AccessibilityNodeInfo.ACTION_SET_TEXT, text) }
            probes += probe("ime-focus") { perform(id("strict_field"), AccessibilityNodeInfo.ACTION_FOCUS) }
            val target = screen.awaitElement { it.label == "Touch target" }.bounds
            probes += probe("gesture") { session.actions.tapAt(target.centerX, target.centerY) }
            probes += probe("finger") { finger.tap(target.centerX, target.centerY) }
            probes += probe("input-tap") { screen.shell("input tap ${target.centerX} ${target.centerY}") }
            screen.open("ScrollActivity", "Scroll fixture")
            probes += probe("scroll") { perform({ it.scrollable }, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }
            screen.open("PressActivity", "Press fixture")
            probes += probe("refused-click") { assertFalse(perform({ it.label == "DEAF" }, AccessibilityNodeInfo.ACTION_CLICK)) }
        }
        val sdk = Build.VERSION.SDK_INT
        for (probe in probes) Log.i(TAG, probe.line(sdk))
        fun of(case: String) = probes.single { it.case == case }
        fun origins(case: String) = of(case).touches.map { (touch, _) -> touch.origin }.filter { it != TouchOrigin.SIGNAL }
        // On every API level, so that the probe fails on a device on which Android tells the watcher of Kestrel's actions
        // otherwise than OwnActions expects: one note for each click, refused or not, and none for another action.
        for (case in listOf("click", "long-click", "refused-click")) assertEquals(of(case).line(sdk), listOf(TouchOrigin.CLICK_NOTE), origins(case))
        for (case in listOf("set-text", "ime-focus", "scroll")) assertEquals(of(case).line(sdk), emptyList<TouchOrigin>(), origins(case))
        assertEquals(of("gesture").line(sdk), listOf(TouchOrigin.GESTURE), origins("gesture"))
        assertEquals(of("input-tap").line(sdk), listOf(TouchOrigin.INJECTED), origins("input-tap"))
        assertEquals(of("finger").line(sdk), listOf(TouchOrigin.FINGER), origins("finger"))
    }

    @Test
    fun aFingerOneSecondAfterKestrelsClickIsTheOwners() = runBlocking {
        TestFinger(screen.automation).use { finger ->
            screen.open("ViewsActivity", "Views fixture")
            val send = screen.awaitElement(predicate = id("send_button"))
            val target = screen.awaitElement { it.label == "Touch target" }.bounds
            assertTrue(session.startTouchWatcher())
            screen.awaitInputWindow(WATCHER)
            val owners = Channel<Unit>(Channel.UNLIMITED)
            val collector = launch(start = CoroutineStart.UNDISPATCHED) { session.ownerTouches.collect { owners.send(it) } }

            assertEquals(ActionResult.Done(ActionMethod.ACTION), session.actions.tap(send.key))
            screen.awaitElement { it.label == "Clicked Send" }
            delay(1_000)
            assertTrue("Kestrel's own click was reported as the owner's touch", owners.tryReceive().isFailure)

            finger.tap(target.centerX, target.centerY)
            withTimeout(3_000) { owners.receive() }
            collector.cancel()
        }
        Unit
    }

    @Test
    fun aFingerRightAfterTheWatcherStartsIsTheOwnersAfterAnEarlierClick() = runBlocking {
        TestFinger(screen.automation).use { finger ->
            screen.open("ViewsActivity", "Views fixture")
            val send = screen.awaitElement(predicate = id("send_button"))
            val target = screen.awaitElement { it.label == "Touch target" }.bounds
            assertTrue(session.startTouchWatcher())
            screen.awaitInputWindow(WATCHER)
            val owners = Channel<Unit>(Channel.UNLIMITED)
            val collector = launch(start = CoroutineStart.UNDISPATCHED) { session.ownerTouches.collect { owners.send(it) } }
            session.actions.tap(send.key)
            screen.awaitElement { it.label == "Clicked Send" }

            // As when a task starts the watcher again: what Kestrel did before can hide no touch of the owner's.
            session.stopTouchWatcher()
            assertTrue(session.startTouchWatcher())
            screen.awaitInputWindow(WATCHER)
            finger.tap(target.centerX, target.centerY)

            withTimeout(3_000) { owners.receive() }
            delay(500)
            assertTrue("More than the finger's touch was reported", owners.tryReceive().isFailure)
            collector.cancel()
        }
        Unit
    }

    /**
     * Branch B on the device (review M2 of the touch fix de4eeb7): a change of the focused field's text is no signal while
     * no keyboard shows, as when an app fills its own field, and the same change while the keyboard shows is the owner's
     * typing, one signal. Each change is one key of `input text`, which edits the field as a keyboard does and bypasses
     * Kestrel's own actions; a text that an accessibility service sets reports no text change on Android 17 (the probe's
     * set-text case). The second half reads Android's real window list, so it fails when Kestrel no longer sees the
     * keyboard's window.
     */
    @Test
    fun onBranchBATextChangeOfTheFocusedFieldCountsOnlyWhileTheKeyboardShows() = runBlocking {
        screen.withTouchSource(TouchSource(TouchBranch.B)) {
            TestFinger(screen.automation).use { finger ->
                screen.open("EditActivity", "Edit fixture")
                assertTrue(session.startTouchWatcher())
                screen.awaitInputWindow(WATCHER)
                fun Probe.signals() = touches.count { (touch, _) -> touch.deviceId == OwnActions.SIGNAL_DEVICE }

                assertTrue(perform(id("text_notes"), AccessibilityNodeInfo.ACTION_FOCUS))
                screen.awaitFocus("text_notes")
                screen.awaitKeyboard(shown = false)
                val app = probe("change without a keyboard") { screen.shell("input text a") }
                screen.awaitLine("Notes: \"a\" 1-1")
                assertEquals("A text change without a keyboard was a signal: ${app.line(Build.VERSION.SDK_INT)}", 0, app.signals())

                val notes = screen.field("text_notes").bounds
                finger.tap(notes.centerX, notes.centerY)
                screen.awaitKeyboard(shown = true)
                // The tap's own signals end before the typing starts.
                delay(1_000)
                val owner = probe("typing with the keyboard") { screen.shell("input text b") }
                screen.awaitLine("Notes: \"ab\" 2-2")
                assertEquals("The typing with the keyboard up was not one signal: ${owner.line(Build.VERSION.SDK_INT)}", 1, owner.signals())
            }
        }
    }

    // A field that refuses the focus action gets a click instead, which is Kestrel's as any other.
    @Test
    fun theClickThatFocusesAFieldBeforeTypingAndPastingIsNotTheOwnersTouch() = runBlocking {
        for ((case, edit) in listOf<Pair<String, suspend (String) -> ActionResult>>(
            "typing" to { key -> screen.typeWhole(key, "Strict text") },
            "selecting" to { key -> session.text.clipboard(key, held = "", ClipboardKind.COPY) },
        )) {
            screen.open("ViewsActivity", "Views fixture", "--ez refuse_focus true")
            val field = screen.awaitElement(predicate = id("strict_field"))
            assertTrue(session.startTouchWatcher())
            screen.awaitInputWindow(WATCHER)

            val touches = probe(case) { edit(field.key) }.touches.map { it.first }

            assertEquals("$case did not click the field: $touches", listOf(TouchOrigin.CLICK_NOTE), touches.map { it.origin })
            assertFalse("$case was taken for the owner's touch: $touches", touches.single().owner)
        }
    }

    /** Keeps Kestrel's main thread, on which the watcher gets every touch, busy for [BUSY_MILLIS] from now on, as a busy phone does. */
    private fun keepBusy() {
        val busy = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            busy.countDown()
            SystemClock.sleep(BUSY_MILLIS)
        }
        assertTrue("Kestrel's main thread did not get busy", busy.await(5, TimeUnit.SECONDS))
    }

    /**
     * Taps "Send" as the agent does, on a phone that gets busy right at the press, so that Kestrel's main thread handles
     * Android's note of the click only after [BUSY_MILLIS], runs [meanwhile] before that, and gives what reached the watcher.
     */
    private suspend fun touchesOfABusyClick(meanwhile: suspend (target: ScreenElement) -> Unit = {}): List<Touch> {
        screen.open("ViewsActivity", "Views fixture")
        val send = screen.awaitElement(predicate = id("send_button"))
        val target = screen.awaitElement { it.label == "Touch target" }
        assertTrue(session.startTouchWatcher())
        screen.awaitInputWindow(WATCHER)
        val busy = object : PressDispatch {
            override fun dispatching() = keepBusy()

            override fun notDispatched() = Unit
        }
        return probe("busy-click") {
            coroutineScope {
                launch(Dispatchers.IO) { assertEquals(ActionResult.Done(ActionMethod.ACTION), session.actions.tap(send.key, dispatch = busy)) }
                delay(BUSY_MILLIS / 3)
                meanwhile(target)
            }
        }.touches.map { it.first }
    }

    private fun assertOnlyKestrelsLateClick(touches: List<Touch>) {
        assertEquals("The click did not reach the watcher once: $touches", 1, touches.size)
        assertTrue("The click's note was not late: $touches", checkNotNull(touches.single().sinceNodeActionMillis) > BUSY_MILLIS / 2)
        assertFalse("Kestrel's own click was taken for the owner's touch: $touches", touches.single().owner)
    }

    @Test
    fun kestrelsClickThatABusyPhoneTellsLateIsNotTheOwnersTouch() = runBlocking {
        assertOnlyKestrelsLateClick(touchesOfABusyClick())
    }

    // As after a hand-over, a pause or a wait for the screen, when a round starts the watcher that still runs again.
    @Test
    fun kestrelsClickThatABusyPhoneTellsAfterTheWatcherIsStartedAgainIsNotTheOwnersTouch() = runBlocking {
        assertOnlyKestrelsLateClick(touchesOfABusyClick { assertTrue(session.startTouchWatcher()) })
    }

    @Test
    fun aFingerBeforeABusyPhoneHasToldKestrelsClickIsTheOwners() = runBlocking {
        TestFinger(screen.automation).use { finger ->
            val touches = touchesOfABusyClick { target -> finger.tap(target.bounds.centerX, target.bounds.centerY) }

            assertEquals("The click and the finger did not reach the watcher: $touches", 2, touches.size)
            assertEquals("The owner's touch is not the finger's: $touches", TouchOrigin.FINGER, touches.single { it.owner }.origin)
        }
    }
    private companion object {
        const val WATCHER = "Kestrel touch watcher"
        const val TAG = "KestrelProbe"
        const val PROBE_MILLIS = 1_000L

        const val BUSY_MILLIS = 1_500L
    }
}
