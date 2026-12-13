package dev.kestrel.eval.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one reader of `uiautomator dump /dev/tty` (plan 9A, Task 1): its nodes, their attributes and the dump's completeness. */
class UiDumpTest {
    @Test
    fun readsEachNodesAttributesAndBounds() {
        val dump = UiDump.parse(
            "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">" +
                "<node index=\"0\" text=\"Alarm\" resource-id=\"com.example.clock:id/tab\" class=\"android.widget.TextView\" package=\"com.example.clock\" " +
                "content-desc=\"Alarm tab\" selected=\"true\" scrollable=\"false\" bounds=\"[0,2200][270,2340]\">" +
                "<node index=\"1\" text=\"\" package=\"com.example.clock\" scrollable=\"true\" selected=\"false\" bounds=\"[0,300][1080,2100]\" /></node>" +
                "</hierarchy>UI hierchary dumped to: /dev/tty",
        )
        assertTrue(dump.complete)
        assertEquals(2, dump.nodes.size)
        val tab = dump.nodes[0]
        assertEquals("Alarm", tab.text)
        assertEquals("Alarm tab", tab.description)
        assertEquals("com.example.clock", tab.packageName)
        assertEquals("com.example.clock:id/tab", tab.resourceId)
        assertTrue(tab.selected)
        assertFalse(tab.scrollable)
        assertEquals(UiBounds(0, 2200, 270, 2340), tab.bounds)
        assertEquals(135 to 2270, tab.bounds!!.centre)
        val list = dump.nodes[1]
        assertEquals("", list.text)
        assertNull(list.description)
        assertNull(list.resourceId)
        assertTrue(list.scrollable)
        assertFalse(list.selected)
    }

    @Test
    fun decodesTheEntitiesOfXmlAndKeepsAnInvalidReferenceAsWritten() {
        val dump = UiDump.parse(
            "<hierarchy><node text=\"Tom &amp; Ana &lt;3 &gt; &quot;hi&quot; &apos;x&apos; &#65;&#x42; &#xFFFFFFF;\" /></hierarchy>",
        )
        assertEquals("Tom & Ana <3 > \"hi\" 'x' AB &#xFFFFFFF;", dump.nodes.single().text)
    }

    @Test
    fun aDumpWithoutItsWholeHierarchyIsIncompleteAndANodeWithoutBoundsHasNone() {
        assertFalse(UiDump.parse("ERROR: could not get idle state.").complete)
        assertFalse(UiDump.parse("<hierarchy><node text=\"8:50\" bounds=\"[0,0][10,10]\" />").complete)
        val node = UiDump.parse("<hierarchy><node text=\"8:50\" /></hierarchy>").nodes.single()
        assertNull(node.bounds)
        assertNull(node.packageName)
    }

    @Test
    fun readsTheScreenWithUiautomatorsDumpToItsTerminal() {
        val adb = FakeAdb()
        adb.on("uiautomator dump /dev/tty") { "<hierarchy><node text=\"Hello\" /></hierarchy>" }
        val dump = UiDump.read(Device(adb, TestDevice(adb.serial, DeviceKind.EMULATOR, 37, TestAvdFixtures.OWNER), FakeClock()))
        assertTrue(dump.complete)
        assertEquals(listOf("Hello"), dump.nodes.map { it.text })
        assertEquals(listOf("uiautomator", "dump", "/dev/tty"), UiDump.COMMAND)
    }
}
