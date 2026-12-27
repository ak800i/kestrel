package dev.kestrel.agent.loop

import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.safety.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DoingTest {
    private fun deed(category: Category = Category.READING, field: String? = null, vararg payloads: String) = Deed(category, "Keep", field, payloads.toList())

    private fun tap(reason: String, category: Category = Category.READING, vararg payloads: String): String? =
        Doing.of(AgentCall.Tap(3, reason, Category.READING), deed(category, payloads = payloads))

    private fun type(field: String?): String? =
        Doing.of(AgentCall.TypeText(3, "I'm late", "Typing I'm late to Ana", Category.TYPING_REQUEST), deed(Category.TYPING_REQUEST, field))

    @Test
    fun aPressSaysItsReason() {
        assertEquals("Opening the shopping list", tap("Opening the shopping list."))
        assertEquals("Opening the list \"Weekend shopping\"", tap("Opening the list \"Weekend shopping\""))
    }

    @Test
    fun aStepThatOnlyReadsSaysNothing() {
        assertNull(Doing.of(AgentCall.Scroll(Direction.DOWN, null, "Looking for the note", Category.READING), deed()))
        assertNull(Doing.of(AgentCall.Wait(2, "Waiting for the page"), deed()))
        assertNull(Doing.of(AgentCall.Back("Going back to the list"), deed()))
    }

    @Test
    fun aReasonThatSaysNothingConcreteIsLeftOut() {
        assertNull(tap("Doing step 3"))
        assertNull(tap("to continue"))
        assertNull(tap("  "))
    }

    @Test
    fun typingNamesTheFieldByItsShortPurposeAndTheApp() {
        assertEquals("Typing into \"Title\" in Keep", type("Title"))
        assertEquals("Typing into \"Type a message\" in Keep", type("Type a message…"))
        assertEquals("Typing in Keep", type("Write here what you want to say"))
        assertEquals("Typing in Keep", type(null))
    }

    // Privacy: the model's reason for a press that writes or sends can hold the message, however short and unquoted.
    @Test
    fun aPressThatWritesOrSendsNeverSaysTheMessage() {
        assertEquals("Sending in Keep", tap("Telling Ana I'm late", Category.SENDING))
        assertEquals("Sending in Keep", tap("to continue", Category.SENDING))
        assertEquals("Pasting in Keep", tap("Pasting I'm late into the chat"))
        assertEquals("Replying in Keep", tap("Replying I'm late to Ana", Category.TYPING_REQUEST))
        assertEquals("Opening Ana's chat", tap("Opening Ana's chat to say I'm late"))
        assertEquals("Adding the text to the note", tap("Adding 'I'm late' to the note", Category.TYPING_REQUEST))
        assertNull(tap("Saving the note I'M LATE", Category.TYPING_REQUEST, "I'm late"))
    }

    @Test
    fun openingSomethingNamesOnlyWhatOpens() {
        assertEquals("Opening Keep", Doing.of(AgentCall.OpenApp("keep", "Opening Keep to note I'm late"), deed()))
        assertNull(Doing.of(AgentCall.OpenApp("keep", "Opening Keep"), Deed(Category.READING, app = null)))
        val link = AgentCall.OpenDeepLink("sms:?body=I'm late", "Texting I'm late", null)
        assertEquals("Opening Keep", Doing.of(link, deed()))
        assertEquals("Opening a link", Doing.of(link, Deed(Category.READING, app = null)))
    }
}
