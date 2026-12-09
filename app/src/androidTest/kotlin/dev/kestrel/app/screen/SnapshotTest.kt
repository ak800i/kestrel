package dev.kestrel.app.screen

import android.app.KeyguardManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.devicetest.TestAvdRole
import dev.kestrel.screen.act.ActionMethod
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.ReadingOrder
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.read.ScreenChangeTracker
import dev.kestrel.testavds.AvdRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
    fun theKeyguardIsAScreenWithAnActiveWindowWhoseSnapshotWaitsForNoOtherScreen() = runBlocking {
        val keyguard = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(KeyguardManager::class.java)
        // Only on the clean twin, whose lock screen is off: the swipe keyguard, without a credential, is turned on for the
        // test and off again, and a screen locked with a credential could not be dismissed.
        assumeTrue("needs the clean test AVD", TestAvdRole.current == AvdRole.CLEAN)
        val disabled = screen.shell("cmd lock_settings get-disabled").trim()
        assumeTrue("needs a test AVD without a lock screen", disabled == "true")
        try {
            screen.shell("cmd lock_settings set-disabled false")
            screen.shell("input keyevent KEYCODE_SLEEP")
            delay(1_000)
            screen.shell("input keyevent KEYCODE_WAKEUP")
            withTimeout(10_000) { while (!keyguard.isKeyguardLocked) delay(100) }
            // Past the check of 1.5 s that the keyguard's own window events start.
            delay(2_000)

            screen.session.snapshots.invalidate()
            val started = SystemClock.uptimeMillis()
            val snapshot = screen.session.snapshots.current().snapshot
            val took = SystemClock.uptimeMillis() - started

            // Design spec 9.2: the keyguard has no app window, but an active one, so it is a screen, not the list between two.
            assertFalse(ScreenTree.betweenScreens(snapshot))
            assertTrue("The keyguard's snapshot took $took ms", took < ScreenChangeTracker.SETTLE_MAX_MILLIS)
        } finally {
            // The lock screen goes off first, so that nothing below can leave the twin with it on; each step on its own.
            runCatching { screen.shell("cmd lock_settings set-disabled true") }
            runCatching { screen.shell("wm dismiss-keyguard") }
            runCatching { screen.shell("input keyevent KEYCODE_WAKEUP") }
        }
    }

    @Test
    fun theSnapshotAfterATapThatOpensAnotherScreenShowsThatScreen() = runBlocking {
        // While Android runs the transition, its window list has no active window and no app window (design spec, section
        // 9.2); before the snapshots waited for it, 14 of 15 snapshots right after such a tap showed no app on kestrel-api37b.
        repeat(3) {
            screen.open("FixturesActivity", "Kestrel fixtures")
            val views = screen.awaitElement { it.label == "VIEWS" }

            assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.session.actions.tap(views.key))
            val snapshot = screen.session.snapshots.current().snapshot
            assertTrue(snapshot.elements.any { it.packageName == FIXTURES && it.label == "SEND" })
        }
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

    /**
     * Fix 95 of plan 8F: Android reports the slide of a chat that opens in steps, and holds the window, its bounds and its
     * nodes alike, at a midway point until the next step, up to 0.46 s later on kestrel-api37. A snapshot from that point
     * passed the place check, the agent's confirmation captured the field's bounds there, and the read after the yes found
     * the field elsewhere. The first snapshot that shows the chat must show it where it comes to rest, filling the screen,
     * with the field where it stays; each open is the agent's tap on the chat's row.
     */
    @Test
    fun theFirstSnapshotOfAnOpeningChatShowsItWhereItComesToRest() = runBlocking {
        screen.open("MessengerActivity", "Chats")
        val screenBounds = screen.session.screenBounds
        repeat(OPENS) { open ->
            val row = screen.awaitElement { it.clickable && it.label?.contains("Bread and milk") == true }
            assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.session.actions.tap(row.key))

            val field = screen.awaitElement { it.packageName == FIXTURES && it.editable && it.label == "Message" }
            val window = screen.session.snapshots.current().snapshot.windows.single { it.id == field.windowId }
            delay(REST_MILLIS)
            screen.session.snapshots.invalidate()
            val rested = screen.session.snapshots.current().snapshot.element(field.key)

            assertEquals("Open ${open + 1}: the chat's window", screenBounds, window.bounds)
            assertEquals("Open ${open + 1}: the message field", rested?.bounds, field.bounds)
            screen.shell("input keyevent KEYCODE_BACK")
            // Back at the list, with the chat's window gone, so that the next open's field is the new chat's.
            withTimeout(WAIT_MILLIS) {
                while (screen.session.snapshots.current().snapshot.elements.any { it.packageName == FIXTURES && it.editable }) delay(100)
            }
        }
    }

    /**
     * Fix 95 of plan 8F, review: an app's window that Android lays out inside the system bars and the display cutout, as
     * it lays out an app that does not draw edge to edge, rests there, in portrait and in landscape. The place check
     * reads where Android rests a window at the time of the check, so it follows the rotation, and it holds such a window
     * no longer than one that draws edge to edge.
     */
    @Test
    fun aWindowInsideTheSystemBarsRestsThereInPortraitAndInLandscape() = runBlocking {
        val saved = listOf("accelerometer_rotation", "user_rotation").associateWith { screen.shell("settings get system $it").trim() }
        try {
            screen.shell("settings put system accelerometer_rotation 0")
            for (rotation in listOf(0, 1)) {
                screen.shell("settings put system user_rotation $rotation")
                withTimeout(WAIT_MILLIS) {
                    while (screen.session.screenBounds.let { it.right - it.left > it.bottom - it.top } != (rotation == 1)) delay(100)
                }
                screen.open("InsetActivity", "Inset fixture")

                val live = screen.session.snapshots.current()
                val window = live.snapshot.windows.single { it.kind == WindowKind.APPLICATION && it.packageName == FIXTURES }
                assertNotEquals("Rotation $rotation: Android laid the fixture out edge to edge", screen.session.screenBounds, window.bounds)
                assertFalse("Rotation $rotation: the fixture's window counts as midway", live.mayBeMidway(window.id, screen.session.restingPlace))
            }
        } finally {
            fun restore(name: String) {
                val value = saved.getValue(name)
                screen.shell(if (value == "null") "settings delete system $name" else "settings put system $name $value")
            }
            // The rotation first, while it is still locked, and back in it before the lock goes: Android writes the
            // rotation that the screen has into user_rotation when the lock changes.
            restore("user_rotation")
            val landscape = saved["user_rotation"] == "1" || saved["user_rotation"] == "3"
            withTimeout(WAIT_MILLIS) {
                while (screen.session.screenBounds.let { it.right - it.left > it.bottom - it.top } != landscape) delay(100)
            }
            restore("accelerometer_rotation")
            restore("user_rotation")
        }
    }
    private companion object {
        const val COST_RUNS = 21
        const val COST_TAG = "TextBoundsCost"

        // Enough opens that the gap showed: before the fix, the first open already gave a snapshot from a midway point.
        const val OPENS = 8

        // Longer than a whole transition (design spec, section 9.2).
        const val REST_MILLIS = 1_500L
        const val WAIT_MILLIS = 5_000L
    }
}
