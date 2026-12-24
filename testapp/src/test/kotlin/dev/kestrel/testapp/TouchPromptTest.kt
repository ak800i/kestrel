package dev.kestrel.testapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TouchPromptTest {
    private var now = 1_000L
    private val prompt = TouchPrompt { now }

    @Test
    fun saysToWaitUntilArmedAndCountsATouchBeforeThePromptAsEarly() {
        assertEquals("WAIT" to "Do not touch the screen yet.", prompt.words())

        prompt.touched()

        assertEquals("phase=waiting target=none left=none outcome=none early=1 touches=0 late=0", prompt.answer())
    }

    @Test
    fun showsTouchNowWithItsCountdownAndCountsATouchInTheWindow() {
        prompt.arm(TouchPrompt.Target.BUTTON, 25)
        now += 4_200

        assertEquals("TOUCH NOW" to "Tap the button TAP HERE once.", prompt.words())
        assertEquals(21, prompt.secondsLeft())
        prompt.touched()
        assertEquals("phase=armed target=button left=21 outcome=none early=0 touches=1 late=0", prompt.answer())
    }

    @Test
    fun aTouchAfterTheCountdownRanOutIsLateNotInTheWindow() {
        prompt.arm(TouchPrompt.Target.SCREEN, 20)
        now += 20_000
        prompt.touched()
        now += 1

        assertEquals("TIME IS UP" to "Checking whether Kestrel saw a touch.", prompt.words())
        prompt.touched()
        assertEquals("phase=armed target=screen left=0 outcome=none early=0 touches=1 late=1", prompt.answer())
    }

    @Test
    fun repliesWithItsAnswerAndTheWordsThatTheScreenShows() {
        prompt.arm(TouchPrompt.Target.SCREEN, 20)

        assertEquals("phase=armed target=screen left=20 outcome=none early=0 touches=0 late=0;TOUCH NOW;Touch the middle of the screen once.", prompt.reply())
    }

    @Test
    fun refusesAWindowShorterThanTwentySeconds() {
        assertThrows(IllegalArgumentException::class.java) { prompt.arm(TouchPrompt.Target.SCREEN, 19) }
        assertEquals("phase=waiting target=none left=none outcome=none early=0 touches=0 late=0", prompt.answer())
    }

    @Test
    fun showsEachResultAndAResetForgetsTheTouchesOfTheWindowBefore() {
        prompt.touched()
        prompt.arm(TouchPrompt.Target.SCREEN, 20)
        prompt.touched()

        prompt.finish(TouchPrompt.Outcome.ACTED)
        assertEquals("TOUCH REGISTERED" to "Touch registered. Kestrel stopped its task.", prompt.words())
        prompt.finish(TouchPrompt.Outcome.NOT_ACTED)
        assertEquals("TOUCH REGISTERED" to "Touch registered, but Kestrel did not stop its task.", prompt.words())
        prompt.finish(TouchPrompt.Outcome.NONE)
        assertEquals("NO TOUCH" to "No touch was detected.", prompt.words())
        assertEquals("phase=finished target=none left=none outcome=no-touch early=1 touches=1 late=0", prompt.answer())

        prompt.reset()
        prompt.arm(TouchPrompt.Target.SCREEN, 20)
        assertEquals("phase=armed target=screen left=20 outcome=none early=0 touches=0 late=0", prompt.answer())
    }
}
