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
