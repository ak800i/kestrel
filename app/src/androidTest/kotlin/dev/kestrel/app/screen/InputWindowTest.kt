package dev.kestrel.app.screen

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [InputWindow.takesInput] on the lines that kestrel-api37's `dumpsys input` gave while the touch watcher stopped and
 * started again (the debugging of OwnActionsTest, 2026-11-29): only a visible window with a live input channel counts.
 */
@RunWith(AndroidJUnit4::class)
class InputWindowTest {
    private fun window(name: String, config: String, frame: String) =
        "      6: name=$name, id=2484, displayId=0, inputConfig=$config, alpha=1, frame=$frame, globalScale=1, " +
            "applicationInfo.name=, applicationInfo.token=<null>, touchableRegion=<empty>, ownerPid=5335, ownerUid=10213, " +
            "dispatchingTimeout=5000ms, token=0x72587f4fd3d0, touchOcclusionMode=BLOCK_UNTRUSTED"

    private fun channel(name: String) = "    734: channelName='$name', status=NORMAL, isFocusMonitor=false, responsive=true"

    private val shown = "NOT_FOCUSABLE | TRUSTED_OVERLAY | WATCH_OUTSIDE_TOUCH"

    @Test
    fun aVisibleWindowWithItsChannelTakesInput() {
        val dump = listOf(window("d9ca689 $WATCHER", shown, "[0,0][1,1]"), channel("d9ca689 $WATCHER")).joinToString("\n")
        assertTrue(InputWindow.takesInput(dump, WATCHER))
    }

    // One UI 5.1 (the A71) quotes a window's name, names its channel after the window with " (server)", and lists each
    // connection with its window's name and a filter before its status (plan 9C, Task 17: OwnActionsTest's wait for the
    // touch watcher's input timed out there). The lines as the A71 gave them, with the dispatcher's own numbers.
    @Test
    fun oneUisLinesCountTheWindowAndItsChannel() {
        val window = "  3: name='10010ae $WATCHER', id=25414, displayId=0, inputConfig=NOT_FOCUSABLE | PREVENT_SPLITTING | TRUSTED_OVERLAY | " +
            "WATCH_OUTSIDE_TOUCH, alpha=1.00, frame=[0,0][1,1], globalScale=1.000000, samsungFlags=0x0, applicationInfo.name=, " +
            "applicationInfo.token=<null>, touchableRegion=[0,0][1,1], pTouchableRegion=<empty>, 1HXY=[0.0, 0.0, 1.000], ownerPid=1004, " +
            "ownerUid=10334, dispatchingTimeout=5000ms, hasToken=true, touchOcclusionMode=BLOCK_UNTRUSTED"
        val channel = "    687: channelName='10010ae $WATCHER (server)', windowName='10010ae $WATCHER (server)', filter=0xffff, " +
            "status=NORMAL, monitor=false, responsive=true"
        assertTrue(InputWindow.takesInput(listOf(window, channel).joinToString("\n"), WATCHER))
        val other = channel.replace("10010ae", "e433006")
        assertFalse(InputWindow.takesInput(listOf(window, other).joinToString("\n"), WATCHER))
    }

    @Test
    fun aRemovedWindowThatIsStillListedWithoutItsChannelTakesNone() {
        val dump = listOf(window("e433006 $WATCHER", shown, "[0,0][1,1]"), channel("d9ca689 $WATCHER")).joinToString("\n")
        assertFalse(InputWindow.takesInput(dump, WATCHER))
    }

    @Test
    fun aNewWindowBeforeItsFirstFrameTakesNone() {
        val dump = listOf(window("d9ca689 $WATCHER", "NOT_VISIBLE | $shown", "[0,0][0,0]"), channel("d9ca689 $WATCHER")).joinToString("\n")
        assertFalse(InputWindow.takesInput(dump, WATCHER))
    }

    private companion object {
        const val WATCHER = "Kestrel touch watcher"
    }
}
