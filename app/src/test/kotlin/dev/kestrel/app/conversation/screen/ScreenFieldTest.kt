package dev.kestrel.app.conversation.screen

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenFieldTest {
    private val saved = SavedStateHandle()
    private val told = mutableListOf<Boolean>()
    private val field = ScreenField(saved, told::add)

    /** Send takes the screen to the back before it draws again, so the empty field must count at once. */
    @Test
    fun aSentTextCountsAsNoWritingWhenTheScreenComesBack() {
        field.inFront(true)
        field.text = "Look at the fixture"
        field.send { true }
        field.inFront(false)
        told.clear()

        field.inFront(true)

        assertEquals(listOf(false), told)
        assertEquals("", field.text)
    }

    @Test
    fun wordsCountAsWritingOnlyWhileTheScreenIsInFrontAndTheFieldHoldsThem() {
        field.inFront(true)
        field.text = "a"
        field.text = "ab"
        field.inFront(false)
        field.inFront(true)
        field.text = " "

        assertEquals(listOf(false, true, false, true, false), told)
    }

    @Test
    fun aTextThatWasNotTakenStaysAlsoForANewScreen() {
        field.text = "half a request"
        field.send { false }

        assertEquals("half a request", ScreenField(saved) {}.text)
    }
}
