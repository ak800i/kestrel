package dev.kestrel.app.screen

import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.act.ScrollDirection
import dev.kestrel.screen.overlay.CARD_ARMING_MILLIS
import dev.kestrel.screen.overlay.CardEnd
import dev.kestrel.screen.overlay.CardQuestion
import dev.kestrel.screen.overlay.NumberPad
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The question card's safety (design D32 items 20 and 21 of sub-project 5; design 10.3 of sub-project 7): it ignores taps
 * for its first 600 ms, comes no sooner than 600 ms after the previous card closed, and while it shows Kestrel performs no
 * gesture and no node action. Each button gives its own number, and the keypad gives the number that the owner typed.
 */
@RunWith(AndroidJUnit4::class)
class QuestionCardTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val session get() = screen.session
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun question(key: Int, text: String, buttons: List<String> = listOf("Confirm", "Cancel")) = CardQuestion(key, text, buttons, MORE)

    // The card's stamp, which it takes on the main thread at the tap (plan 7F): the clock then. An answer whose stamp is
    // no earlier than the clock just before the tap was sent proves that the stamp was taken at the tap, not when the
    // question was asked.
    private val atTap: () -> Long = {
        check(Looper.getMainLooper().isCurrentThread) { "The card stamped its tap off the main thread" }
        SystemClock.uptimeMillis()
    }

    // The stamp of answer [end], which must be from the tap that was sent at [before] or later.
    private fun stampAfter(before: Long, end: CardEnd<Long>): Long {
        val stamp = (end as? CardEnd.Answered<Long>)?.stamp ?: throw AssertionError("The card gave no answer: $end")
        assertTrue("The answer's stamp $stamp is from before the tap at $before", stamp >= before)
        return stamp
    }

    private suspend fun awaitButton(label: String): Rect = withTimeout(5_000) {
        var found = screen.overlayButton(label)
        while (found == null) {
            delay(20)
            found = screen.overlayButton(label)
        }
        found
    }

    private fun tap(bounds: Rect) {
        screen.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
    }

    @Test
    fun aTapInTheCardsFirst600MillisecondsDoesNothing() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val asked = SystemClock.uptimeMillis()
        val answer = async { session.ask(question(1, "Delete the test draft?"), atTap) }
        val confirm = awaitButton("Confirm")

        tap(confirm)
        // The card was on the screen for less time than since the question; a slow emulator cannot check the delay.
        if (SystemClock.uptimeMillis() - asked >= CARD_ARMING_MILLIS) {
            answer.cancel()
            assumeTrue("The tap came too late to check the delay", false)
        }
        delay(300)
        assertTrue("A tap within the card's first 600 ms answered it", answer.isActive)

        delay(CARD_ARMING_MILLIS)
        val before = SystemClock.uptimeMillis()
        tap(confirm)
        val end = withTimeout(5_000) { answer.await() }
        assertEquals(CardEnd.Tapped(0, stampAfter(before, end)), end)
    }

    @Test
    fun aNewCardComesNoSoonerThan600MillisecondsAfterThePreviousOneClosed() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val first = async { session.ask(question(1, "Send a test message?"), atTap) }
        awaitButton("Confirm")

        val replaced = SystemClock.uptimeMillis()
        val second = async { session.ask(question(2, "Delete the test draft?"), atTap) }
        assertEquals(CardEnd.Withdrawn, withTimeout(5_000) { first.await() })
        withTimeout(5_000) { while (!screen.overlayShows("Delete the test draft?")) delay(20) }
        val after = SystemClock.uptimeMillis() - replaced
        second.cancel()

        assertTrue("The new card came after $after ms", after >= CARD_ARMING_MILLIS)
    }

    @Test
    fun aQuestionAskedDuringAnotherOnesArmingDelayReplacesIt() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val first = async { session.ask(question(1, "Send a test message?"), atTap) }
        awaitButton("Confirm")
        // The second question waits out the arming delay after the first card closed; the third comes during that wait.
        val second = async { session.ask(question(2, "Delete the test draft?"), atTap) }
        assertEquals(CardEnd.Withdrawn, withTimeout(5_000) { first.await() })
        val third = async { session.ask(question(3, "Call the test number?"), atTap) }
        try {
            assertEquals("The waiting question was not replaced", CardEnd.Withdrawn, withTimeout(5_000) { second.await() })
            withTimeout(5_000) { while (!screen.overlayShows("Call the test number?")) delay(20) }
            assertTrue("The replaced question showed its card", !screen.overlayShows("Delete the test draft?"))
        } finally {
            second.cancel()
            third.cancel()
        }
        withTimeout(5_000) { while (session.cardShowing) delay(50) }
    }

    @Test
    fun noGestureAndNoNodeActionRunWhileTheCardShows() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val send = screen.awaitElement { it.viewId == "$FIXTURES:id/send_button" }
        val field = screen.awaitElement { it.viewId == "$FIXTURES:id/message_field" }
        val answer = async { session.ask(question(1, "Delete the test draft?"), atTap) }
        try {
            awaitButton("Confirm")
            assertTrue(session.cardShowing)

            assertEquals(ActionResult.CARD_OPEN, session.actions.tap(send.key))
            assertEquals(ActionResult.CARD_OPEN, session.actions.longPress(send.key))
            assertEquals(ActionResult.CARD_OPEN, session.actions.tapAt(send.bounds.centerX, send.bounds.centerY))
            assertEquals(ActionResult.CARD_OPEN, session.text.setText(field.key, "Hello", held = ""))
            assertEquals(ActionResult.CARD_OPEN, session.actions.scroll(ScrollDirection.DOWN))
        } finally {
            answer.cancel()
        }
        withTimeout(5_000) { while (session.cardShowing) delay(50) }
        assertTrue(session.snapshots.current().snapshot.elements.any { it.label == "Ready" })
    }

    // Design 10.3 of sub-project 7: a pick over many numbers is answered on the card's own keypad, so that the owner sees
    // the numbers while he enters one; it keeps to the pick's range, and its Move key takes the card off the numbers.
    @Test
    fun theKeypadGivesTheNumberThatTheOwnerTyped() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val answer = async { session.ask(CardQuestion(4, "Which number should I use?", listOf("Cancel"), MORE, NumberPad("Delete digit", "OK", "Move", highest = 20)), atTap) }
        val one = awaitButton("1")
        delay(CARD_ARMING_MILLIS)

        tap(one)
        tap(awaitButton("2"))
        tap(awaitButton("9"))
        // 129 is above the pick's highest number, 20: OK gives nothing.
        tap(awaitButton("OK"))
        delay(SETTLE_MILLIS)
        assertFalse(answer.isCompleted)
        tap(awaitButton("Delete digit"))
        // The card moves to the other end of the screen, off the numbers that it covered, and keeps the number.
        val bottom = awaitButton("OK")
        val moved = SystemClock.uptimeMillis()
        tap(awaitButton("Move"))
        val top = withTimeout(5_000) {
            var found = awaitButton("OK")
            while (found.top >= bottom.top) {
                delay(20)
                found = awaitButton("OK")
            }
            found
        }
        // Review L2: the card arms again where it moved to, so that a tap aimed at what was there answers nothing. The clock
        // is read once the tap has landed, from before the Move tap, so the moved card was showing for less than that; a
        // slow emulator that finds the moved card or lands the tap too late cannot check it.
        // The answer comes from this tap or the next one, so its stamp is no earlier than this tap.
        val before = SystemClock.uptimeMillis()
        tap(top)
        val early = SystemClock.uptimeMillis() - moved < CARD_ARMING_MILLIS
        delay(SETTLE_MILLIS / 5)
        if (early) assertFalse("A tap in the moved card's first 600 ms answered it", answer.isCompleted)
        delay(CARD_ARMING_MILLIS)
        if (!answer.isCompleted) tap(top)

        val end = withTimeout(5_000) { answer.await() }
        assertEquals(CardEnd.Number(12, stampAfter(before, end)), end)
    }

    @Test
    fun aCardsButtonGivesItsOwnNumber() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val answer = async { session.ask(question(5, "Which chat?", listOf("Ana", "Mila", "Marko", "Jovana", "Cancel")), atTap) }
        val marko = awaitButton("Marko")

        delay(CARD_ARMING_MILLIS)
        val before = SystemClock.uptimeMillis()
        tap(marko)

        val end = withTimeout(5_000) { answer.await() }
        assertEquals(CardEnd.Tapped(2, stampAfter(before, end)), end)
    }

    // Spec 12.4 (review of 1.4.0's Task 3): a question can hold an address of 2,048 characters. Its card keeps every button
    // on the screen, also with Android's largest font, and says that there is more to read until the owner has reached the end.
    @Test
    fun aLongQuestionScrollsAndNeverTakesTheButtonsOffTheScreen() = runBlocking {
        val before = screen.shell("settings get system font_scale").trim()
        screen.shell("settings put system font_scale $LARGEST_FONT")
        try {
            withTimeout(5_000) { while (context.resources.configuration.fontScale != LARGEST_FONT) delay(50) }
            screen.open("ViewsActivity", "Views fixture")
            val text = "Fetch a page from kestrel.example? It sends what the address holds.\nhttps://kestrel.example/" + "a".repeat(2_024)
            val answer = async { session.ask(question(6, text, listOf("Confirm", "Cancel", "Speak")), atTap) }
            withTimeout(5_000) { while (!screen.overlayShows(MORE)) delay(20) }

            val display = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            for (label in listOf("Confirm", "Cancel", "Speak")) {
                val button = awaitButton(label)
                assertTrue("$label at $button is not wholly on the screen $display", !button.isEmpty && display.contains(button))
            }
            val confirm = awaitButton("Confirm")
            val step = display.height() / 10
            withTimeout(20_000) {
                while (screen.overlayShows(MORE)) {
                    screen.shell("input swipe ${display.centerX()} ${confirm.top - step} ${display.centerX()} ${confirm.top - 3 * step} 200")
                    delay(SETTLE_MILLIS)
                }
            }
            assertTrue(answer.isActive)
            tap(awaitButton("Cancel"))
            assertTrue(withTimeout(5_000) { answer.await() } is CardEnd.Tapped)
        } finally {
            screen.shell(if (before == "null") "settings delete system font_scale" else "settings put system font_scale $before")
        }
    }

    @Test
    fun aShortQuestionSaysNothingOfMoreToRead() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val answer = async { session.ask(question(7, "Delete the test draft?"), atTap) }
        awaitButton("Confirm")
        delay(SETTLE_MILLIS)

        assertFalse(screen.overlayShows(MORE))
        answer.cancel()
    }

    private companion object {
        const val MORE = "Scroll to read the rest"
        const val LARGEST_FONT = 2.0f

        /** How long the test waits for the card to settle after a tap that changes nothing, or a move. */
        const val SETTLE_MILLIS = 500L
    }
}
