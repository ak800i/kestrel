package dev.kestrel.agent.loop

import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.safety.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DoingTest {
    private fun tap(reason: String) = AgentCall.Tap(3, reason, Category.TYPING_REQUEST)

    @Test
    fun aStepThatChangesSomethingSaysItsReason() {
        assertEquals("Pasting the copied text into Keep", Doing.of(tap("Pasting the copied text into Keep."), app = null))
        assertEquals("Opening Keep", Doing.of(AgentCall.OpenApp("Keep", "Opening Keep"), app = "Keep"))
    }

    @Test
    fun aStepThatOnlyReadsSaysNothing() {
        assertNull(Doing.of(AgentCall.Scroll(Direction.DOWN, null, "Looking for the note", Category.READING), app = null))
        assertNull(Doing.of(AgentCall.Wait(2, "Waiting for the page"), app = null))
        assertNull(Doing.of(AgentCall.Back("Going back to the list"), app = null))
    }

    @Test
    fun aReasonThatSaysNothingConcreteIsLeftOutAndAnAppsNameTakesItsPlace() {
        assertNull(Doing.of(tap("Doing step 3"), app = null))
        assertNull(Doing.of(tap("to continue"), app = null))
        assertNull(Doing.of(tap("  "), app = null))
        assertEquals("Opening Keep", Doing.of(AgentCall.OpenApp("keep", "need it"), app = "Keep"))
    }

    // Privacy: a message that is being typed is on the screen, never in Kestrel's own words.
    @Test
    fun theTextThatAStepTypesIsNotRepeated() {
        val call = AgentCall.TypeText(3, "I'm ten minutes late, sorry", "Typing I'm ten minutes late, sorry to Ana", Category.TYPING_REQUEST)

        assertEquals("Typing the text to Ana", Doing.of(call, app = null))
    }
}
