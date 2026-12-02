package dev.kestrel.app.screen

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.ReadingOrder
import dev.kestrel.screen.model.WindowKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnapshotTest {
    @get:Rule
    val screen = ScreenServiceRule()

    @Test
    fun viewsAreReadWithTheirNamesStatesAndActions() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")

        val snapshot = screen.session.snapshots.current().snapshot
        val send = snapshot.elements.single { it.viewId == "$FIXTURES:id/send_button" }
        val compose = snapshot.elements.single { it.viewId == "$FIXTURES:id/compose_button" }
        val row = snapshot.elements.single { it.viewId == "$FIXTURES:id/contact_row" }
        val password = snapshot.elements.single { it.viewId == "$FIXTURES:id/password_field" }
        val message = snapshot.elements.single { it.viewId == "$FIXTURES:id/message_field" }

        assertEquals("SEND", send.label)
        assertTrue(send.clickable && ElementAction.CLICK in send.actions)
        assertNull(compose.label)
        assertEquals("compose", compose.suggestedName)
        assertEquals("Ana Petrović Online", row.label)
        assertTrue(password.password && password.editable)
        assertNull(password.text)
        assertEquals("Password", password.label)
        assertNull("An empty field's hint is not its text", message.text)
        assertEquals("Message", message.label)
        assertTrue(snapshot.elements.single { it.label == "Remember me" }.checkable)
        assertTrue(snapshot.windows.any { it.kind == WindowKind.APPLICATION && it.packageName == FIXTURES })
    }

    @Test
    fun keysStayTheSameInANewSnapshotOfTheSameScreen() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        // Only the fixture's keys: on a phone, the keys of the status bar's notification icons hold the notifications' text.
        suspend fun fixtureKeys() =
            screen.session.snapshots.current().snapshot.elements.filter { it.packageName == FIXTURES }.map { it.key }
        val first = fixtureKeys()

        screen.session.snapshots.invalidate()
        val second = fixtureKeys()

        assertEquals(first, second)
    }

    @Test
    fun composeElementsAreRead() = runBlocking {
        screen.open("ComposeActivity", "Compose fixture")

        val elements = screen.session.snapshots.current().snapshot.elements

        assertEquals(1, elements.count { it.clickable && it.label == "Compose button" })
        assertTrue(elements.any { it.checkable && it.label == "Subscribe" })
        assertTrue(elements.any { it.editable })
    }

    @Test
    fun webPageContentIsRead() = runBlocking {
        screen.open("WebActivity", "Web fixture")

        assertTrue(screen.awaitElement { it.label == "Web button" }.clickable)
        screen.awaitElement { it.label == "Web link" }
        screen.awaitElement { it.editable && it.label == "Web field" }
        Unit
    }

    @Test
    fun aSecureWindowCanStillBeRead() = runBlocking {
        screen.open("SecureActivity", "Secure fixture")

        assertTrue(screen.awaitElement { it.label == "SECRET ACTION" }.clickable)
    }

    // Re-check of the eleventh safety fix, F1: a TextView's text box comes from Android's character locations, so the
    // columns of a weighted row, whose views touch, stand apart by their texts. It also logs what the text boxes cost: a
    // snapshot of this screen, which asks for four of them, and one request of a text box on its own.
    @Test
    fun aTextViewsTextBoxIsReadFromItsCharacterLocations() = runBlocking {
        screen.open("ColumnsActivity", "Columns fixture")

        val live = screen.session.snapshots.current()
        val snapshot = live.snapshot

        val years = listOf("2023", "2024", "2025", "2026").map { year -> snapshot.elements.single { it.packageName == FIXTURES && it.text == year } }
        for (year in years) {
            val text = year.textBounds ?: throw AssertionError("No text box for ${year.text}; the snapshot's ${live.textBoxes}")
            // The text's lines may reach a pixel above or below the view, so only its width is compared.
            val inside = text.left >= year.bounds.left && text.right <= year.bounds.right
            assertTrue("${year.text}: $text in ${year.bounds}", inside && text.width * 2 < year.bounds.width)
        }
        assertTrue(ReadingOrder.adjacent(years[0].bounds, years[1].bounds))
        assertFalse(ReadingOrder.adjacent(years[0].textBounds!!, years[1].textBounds!!))
        logCost()
    }

    // The median time of a snapshot of the screen in front, the text boxes that each snapshot asked for and how long they
    // took in all, and the median time of one request of a text box from a node of the fixture.
    private suspend fun logCost() {
        val session = screen.session
        val boxesBefore = session.snapshotTextBoxes
        val boxMillisBefore = session.snapshotTextBoxMillis
        val snapshots = List(COST_RUNS) {
            session.snapshots.invalidate()
            val started = SystemClock.elapsedRealtimeNanos()
            session.snapshots.current()
            SystemClock.elapsedRealtimeNanos() - started
        }.sorted()
        val boxes = (session.snapshotTextBoxes - boxesBefore).toDouble() / COST_RUNS
        val boxMillis = (session.snapshotTextBoxMillis - boxMillisBefore).toDouble() / COST_RUNS
        val node = screen.automation.rootInActiveWindow.findAccessibilityNodeInfosByText("2023").first()
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0)
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 4)
        }
        val requests = List(COST_RUNS) {
            val started = SystemClock.elapsedRealtimeNanos()
            node.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, arguments)
            SystemClock.elapsedRealtimeNanos() - started
        }.sorted()
        Log.i(
            COST_TAG,
            "snapshot median ${snapshots[COST_RUNS / 2] / 1_000} us, text boxes per snapshot $boxes in $boxMillis ms, " +
                "text box median ${requests[COST_RUNS / 2] / 1_000} us",
        )
    }

    @Test
    fun aDialogComesBeforeTheActivityBehindIt() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val showDialog = screen.session.snapshots.current().snapshot.elements.single { it.label == "SHOW DIALOG" }
        screen.shell("input tap ${showDialog.bounds.centerX} ${showDialog.bounds.centerY}")

        val title = screen.awaitElement { it.label == "Delete draft?" }

        val snapshot = screen.session.snapshots.current().snapshot
        assertEquals(title.windowId, snapshot.windows.first { it.kind == WindowKind.APPLICATION }.id)
        assertTrue(snapshot.elements.any { it.label == "KEEP" && it.windowId == title.windowId })
        screen.shell("input keyevent KEYCODE_BACK")
        Unit
    }

    private companion object {
        const val COST_RUNS = 21
        const val COST_TAG = "TextBoundsCost"
    }
}
