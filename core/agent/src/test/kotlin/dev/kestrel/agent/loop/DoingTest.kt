package dev.kestrel.agent.loop

import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.safety.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DoingTest {
    private fun deed(category: Category = Category.READING, field: String? = null, control: String? = null, vararg payloads: String) =
        Deed(category, "Keep", field, control, payloads.toList())

    private fun tap(control: String?, category: Category = Category.READING, vararg payloads: String): String? =
        Doing.of(AgentCall.Tap(3, "Saving the draft I quit.", Category.READING), deed(category, control = control, payloads = payloads))

    private fun type(field: String?): String? =
        Doing.of(AgentCall.TypeText(3, "I'm late", "Typing I'm late to Ana", Category.TYPING_REQUEST), deed(Category.TYPING_REQUEST, field))

    // Privacy: the model's reason, "Saving the draft I quit.", holds the message, so a press is named by its control.
    @Test
    fun aPressNamesItsControlAndItsAppAndNeverTheModelsReason() {
        assertEquals("Tapping Save in Keep", tap("Save", payloads = arrayOf("I quit.")))
        assertEquals("Tapping in Keep", tap(null))
        assertEquals("Holding Save in Keep", Doing.of(AgentCall.LongPress(3, "Saving I quit.", Category.READING), deed(control = "Save")))
        assertEquals("Moving a slider in Keep", Doing.of(AgentCall.SetSlider(3, 40, "Setting it", Category.READING), deed(control = "Volume")))
        assertNull(Doing.of(AgentCall.Tap(3, "Saving the draft I quit.", Category.READING), Deed(Category.READING, app = null)))
    }

    // Privacy: a suggested reply's chip and a chat's row with a button's role show a message as their label.
    @Test
    fun onlyAKnownActionWordNamesAControl() {
        for (word in listOf("Save", "Send", "Delete", "SAVE", "Obri\u0161i")) assertEquals("Tapping $word in Keep", tap(word))
        for (message in listOf("I'm running late", "Ana: I quit", "Call me", "Yes")) assertEquals("Tapping in Keep", tap(message))
    }

    @Test
    fun aLabelThatHoldsATextIsLeftOut() {
        assertEquals("Tapping in Keep", tap("I QUIT", payloads = arrayOf("Dear Ana, I quit.")))
        assertEquals("Tapping in Keep", tap("Draft: I quit", payloads = arrayOf("I quit.")))
        assertEquals("Tapping in Keep", tap("OK", payloads = arrayOf("ok")))
        assertEquals("Tapping Save in Keep", tap("Save", payloads = arrayOf("", "Please save the date")))
    }

    @Test
    fun aStepThatOnlyReadsSaysNothing() {
        assertNull(Doing.of(AgentCall.Scroll(Direction.DOWN, null, "Looking for the note", Category.READING), deed()))
        assertNull(Doing.of(AgentCall.Wait(2, "Waiting for the page"), deed()))
        assertNull(Doing.of(AgentCall.Back("Going back to the list"), deed()))
    }

    @Test
    fun typingNamesTheFieldByItsShortPurposeAndTheApp() {
        assertEquals("Typing into \"Title\" in Keep", type("Title"))
        assertEquals("Typing into \"Type a message\" in Keep", type("Type a message…"))
        assertEquals("Typing in Keep", type("Write here what you want to say"))
        assertEquals("Typing in Keep", type(null))
    }

    @Test
    fun aPressThatSendsNamesTheAppAlone() {
        assertEquals("Sending in Keep", tap("Send", Category.SENDING))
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
