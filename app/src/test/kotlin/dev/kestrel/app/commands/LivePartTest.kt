package dev.kestrel.app.commands

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The parts of a dial pad through Android's accessibility nodes. */
@RunWith(RobolectricTestRunner::class)
class LivePartTest {
    private val views = List(2) { View(RuntimeEnvironment.getApplication()) }

    private fun node(view: Int, text: String) = AccessibilityNodeInfo(views[view]).also { it.text = text }

    // Two fields that look alike get keys by their positions, so after a swap the key of one names the other.
    @Test
    fun aPartIsItsViewWhateverItsKeySays() = runTest {
        val element = ScreenElement(key = "field|0", windowId = 1, bounds = IntRect(0, 0, 100, 100))
        val emptied = mutableListOf<AccessibilityNodeInfo>()
        fun part(node: AccessibilityNodeInfo, key: String = element.key) = LivePart(element.copy(key = key), node, { _, _ -> false }) { cleared, _ ->
            emptied += cleared
            ActionResult.TOO_LONG
        }
        val number = node(0, "064 123 ")

        assertEquals("the same view under another key", part(number), part(node(0, "064"), key = "field|1"))
        assertNotEquals("another view under the same key", part(number), part(node(1, "064 123 ")))
        assertEquals("the exact text", "064 123 ", part(number).read())
        assertEquals("not emptied", false, part(number).clear("064 123 "))
        assertSame(number, emptied.single())
    }
}
