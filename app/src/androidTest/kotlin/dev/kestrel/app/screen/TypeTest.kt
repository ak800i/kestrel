package dev.kestrel.app.screen

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.screen.act.ActionMethod
import dev.kestrel.screen.act.ActionResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TypeTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val actions get() = screen.session.actions

    private suspend fun field(name: String) = screen.awaitElement { it.viewId == "$FIXTURES:id/$name" }

    @Test
    fun setTextUsesTheSetTextActionAndReadsTheTextBack() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")

        assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.typeWhole(field("message_field").key, "Hello Ana"))
        screen.awaitElement { it.viewId == "$FIXTURES:id/message_field" && it.text == "Hello Ana" }
        Unit
    }

    @Test
    fun aFieldKeepsItsKeyWhileTypingAndCanBeCleared() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val key = field("message_field").key

        assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.typeWhole(key, "Hello Ana"))
        assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.typeWhole(key, ""))
        screen.awaitElement { it.key == key && it.text == null }
        Unit
    }

    @Test
    fun anAppThatRefusesSetTextGetsTheInputMethodFromThenOn() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")

        assertEquals(ActionResult.Done(ActionMethod.INPUT_METHOD), screen.typeWhole(field("strict_field").key, "Strict text"))
        assertEquals(ActionResult.Done(ActionMethod.INPUT_METHOD), screen.typeWhole(field("message_field").key, "Typed text"))
        screen.awaitElement { it.viewId == "$FIXTURES:id/strict_field" && it.text == "Strict text" }
        screen.awaitElement { it.viewId == "$FIXTURES:id/message_field" && it.text == "Typed text" }
        Unit
    }

    @Test
    fun aPasswordIsTypedButNeverReadBack() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")

        assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.typeWhole(field("password_field").key, "hunter2"))
        screen.session.snapshots.invalidate()
        assertNull(field("password_field").text)
    }

    @Test
    fun aDisabledFieldIsNotTypedIntoAndDoesNotSwitchTheAppToTheInputMethod() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val disabled = screen.awaitElement { it.editable && it.label == "Disabled field" }

        assertEquals(ActionResult.Failed("The text field is disabled.", untouched = true), screen.typeWhole(disabled.key, "Hello"))
        assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.typeWhole(field("message_field").key, "Hello"))
    }

    @Test
    fun setTextTypesNothingIntoAFieldThatIsNotTheOneTheCallerExpected() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val message = field("message_field")

        // As when an older key now names another field, such as one that became a password field (design D32 item 28).
        assertEquals(ActionResult.FIELD_CHANGED, screen.typeWhole(message.key, "Hello", expected = { it.password }))
        screen.session.snapshots.invalidate()
        assertNull(field("message_field").text)
        assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.typeWhole(message.key, "Hello", expected = { it.editable && !it.password }))
    }

    @Test
    fun setTextRefusesAnElementThatIsNotATextField() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")

        assertTrue(screen.typeWhole(field("send_button").key, "Hello") is ActionResult.Failed)
    }

    // Plan 9B, fix round 2: the agent's type_text with `at` adds its text at the start or the end and keeps the field's text.
    @Test
    fun aTextIsAddedAtTheStartOrTheEndAndTheFieldKeepsItsText() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")
        val key = field("message_field").key
        assertEquals(ActionResult.Done(ActionMethod.ACTION), screen.typeWhole(key, "late"))
        screen.awaitElement { it.key == key && it.text == "late" }

        assertTrue(screen.session.text.insert(key, atStart = false, text = ", sorry", held = "late", expected = { it.editable && !it.password }) is ActionResult.Done)
        screen.awaitElement { it.key == key && it.text == "late, sorry" }
        assertTrue(screen.session.text.insert(key, atStart = true, text = "I'm ", held = "late, sorry", expected = { it.editable && !it.password }) is ActionResult.Done)
        screen.awaitElement { it.key == key && it.text == "I'm late, sorry" }
        // A field that is no longer the one that the caller expected gets nothing.
        assertEquals(ActionResult.FIELD_CHANGED, screen.session.text.insert(key, atStart = false, text = "!", held = "I'm late, sorry", expected = { it.password }))
        screen.session.snapshots.invalidate()
        assertEquals("I'm late, sorry", field("message_field").text)
    }
}
