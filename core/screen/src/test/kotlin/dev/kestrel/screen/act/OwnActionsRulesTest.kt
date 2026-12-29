package dev.kestrel.screen.act

import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnActionsRulesTest {
    private var now = 1_000L

    private fun own(sdk: Int = 37) = OwnActions({ now }, sdk).also { it.watching(true) }

    /** Android's note of a click through an accessibility service: a new event of no device and no tool. */
    private fun note(own: OwnActions) =
        own.classify(deviceId = 0, inputSource = 4098, toolType = MotionEvent.TOOL_TYPE_UNKNOWN, flags = 0, gestureRunning = false, eventTime = now)

    private fun finger(own: OwnActions, deviceId: Int = 5, gestureRunning: Boolean = false, at: Long = now) =
        own.classify(deviceId, inputSource = 4098, toolType = MotionEvent.TOOL_TYPE_FINGER, flags = 0, gestureRunning = gestureRunning, eventTime = at)

    @Test
    fun theGesturesTouchIsKestrelsOnlyWhileItRunsAndAnInjectedToolNever() {
        val own = own()
        fun virtual(toolType: Int, gestureRunning: Boolean) = own.classify(KeyCharacterMap.VIRTUAL_KEYBOARD, 4098, toolType, 0, gestureRunning, eventTime = now)

        assertFalse(virtual(MotionEvent.TOOL_TYPE_UNKNOWN, gestureRunning = true).owner)
        assertTrue(virtual(MotionEvent.TOOL_TYPE_UNKNOWN, gestureRunning = false).owner)
        // The owner's click through scrcpy names its tool, as adb's input tap does; an accessibility gesture names none.
        for (tool in listOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_MOUSE)) {
            assertTrue("tool $tool", virtual(tool, gestureRunning = true).owner)
            assertEquals(TouchOrigin.INJECTED, virtual(tool, gestureRunning = true).origin)
        }
        assertTrue("a finger during the gesture is the owner's", finger(own, gestureRunning = true).owner)
    }

    // The phantom touches of December 2026: a busy main thread makes the note's event only when it gets to it, so neither
    // its time nor its arrival tells when Kestrel clicked.
    @Test
    fun theNoteOfAClickIsKestrelsHoweverLateItComes() {
        for (sdk in listOf(33, 37)) {
            val own = own(sdk)
            assertTrue(own.node(OwnActions.Kind.CLICK) { true })
            now += 5_000

            val late = note(own)
            assertFalse("Android $sdk", late.owner)
            assertEquals(TouchOrigin.CLICK_NOTE, late.origin)
            assertEquals(5_000L, late.afterReturnMillis)
            // Android makes one note per click, so the next one is of another service's click.
            assertTrue("Android $sdk", note(own).owner)
        }
    }

    @Test
    fun theNoteThatComesWhileTheClickStillRunsIsKestrels() {
        val own = own()
        var note: Touch? = null

        own.node(OwnActions.Kind.LONG_CLICK) {
            note = note(own)
            true
        }

        assertFalse(checkNotNull(note).owner)
        assertTrue(note(own).owner)
    }

    @Test
    fun aRefusedClicksNoteIsKestrels() {
        val own = own()
        // Android makes the note before the app answers.
        assertFalse(own.node(OwnActions.Kind.CLICK) { false })

        assertFalse(note(own).owner)
        assertTrue(note(own).owner)
    }

    @Test
    fun aFingerIsTheOwnersWhileAClicksNoteIsStillToComeAndLeavesTheNoteKestrels() {
        val own = own()
        own.node(OwnActions.Kind.CLICK) {
            assertTrue("during the click", finger(own).owner)
            true
        }
        val finger = finger(own)
        assertTrue("right after the click", finger.owner)
        assertEquals(TouchOrigin.FINGER, finger.origin)
        assertTrue("a touchscreen of device 0 would still name its tool", finger(own, deviceId = 0).owner)

        assertFalse(note(own).owner)
    }

    @Test
    fun startingARunningWatcherAgainKeepsTheClicksAndANewWatcherForgetsThem() {
        val own = own()
        own.node(OwnActions.Kind.CLICK) { true }
        own.watching(true)
        assertFalse("the window stayed, so the note still comes", note(own).owner)

        own.node(OwnActions.Kind.CLICK) { true }
        own.watching(false)
        own.node(OwnActions.Kind.CLICK) { true }
        own.watching(true)
        assertTrue("a new window gets no note of an earlier click", note(own).owner)
    }

    @Test
    fun aClickWhoseNoteNeverCameIsForgotten() {
        val own = own()
        own.node(OwnActions.Kind.CLICK) { true }
        now += OwnActions.NOTE_MILLIS + 1

        assertTrue(note(own).owner)
    }

    @Test
    fun aRefusedClickWaitsForItsNoteOnlyAShortTime() {
        val own = own()
        own.node(OwnActions.Kind.CLICK) { false }
        now += OwnActions.REFUSED_NOTE_MILLIS
        assertFalse(note(own).owner)

        own.node(OwnActions.Kind.CLICK) { false }
        now += OwnActions.REFUSED_NOTE_MILLIS + 1
        assertTrue("Android made no note of a click that reached no app", note(own).owner)
    }

    @Test
    fun laterClicksDoNotKeepAMissingNotesPlace() {
        val own = own()
        own.node(OwnActions.Kind.CLICK) { true }
        for (later in 1..2) {
            now += OwnActions.NOTE_MILLIS / 2
            own.node(OwnActions.Kind.CLICK) { true }
            assertFalse(note(own).owner)
        }
        now += 1

        assertTrue("the first click's place ended with its own time", note(own).owner)
    }

    @Test
    fun onlyClicksAndLongClicksMakeANote() {
        val own = own()

        own.node(OwnActions.Kind.SCROLL) { true }
        own.node(OwnActions.Kind.SET_TEXT) { true }
        own.node(OwnActions.Kind.FOCUS) { true }

        assertTrue(note(own).owner)
        assertEquals(OwnActions.Kind.CLICK, OwnActions.kindOf(AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals(OwnActions.Kind.FOCUS, OwnActions.kindOf(AccessibilityNodeInfo.ACTION_FOCUS))
    }

    @Test
    fun aTouchTellsHowLongTheWatcherWaitedForIt() {
        val own = own()
        own.node(OwnActions.Kind.SCROLL) { true }
        now += 2_000

        val late = finger(own, at = now - 1_500)
        assertEquals(1_500L, late.lagMillis)
        assertEquals(2_000L, late.sinceNodeActionMillis)
    }

    @Test
    fun kestrelIsBusyDuringItsActionsAndShortlyAfterThem() {
        val own = own()
        assertFalse(own.busy())

        own.begin()
        assertTrue(own.busy())
        own.end()
        assertTrue(own.busy())
        now += OwnActions.OWN_WINDOW_TAIL_MILLIS
        assertFalse(own.busy())

        own.node(OwnActions.Kind.SCROLL) { true }
        assertTrue(own.busy())
    }

    @Test
    fun aCancelledGestureIsTheOwnersTouchUpToAndroid15WhileTheWatcherRuns() {
        val reported = mutableListOf<Touch>()

        own(sdk = 35).apply { report = { reported += it } }.gestureCancelled()
        assertEquals(listOf(OwnActions.signal()), reported)
        assertTrue(reported.single().owner)
        assertEquals(TouchOrigin.SIGNAL, reported.single().origin)

        own(sdk = 36).apply { report = { reported += it } }.gestureCancelled()
        own(sdk = 33).apply { report = { reported += it }; watching(false) }.gestureCancelled()
        assertEquals(1, reported.size)
    }
}
