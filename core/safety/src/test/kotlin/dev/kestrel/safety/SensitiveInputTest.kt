package dev.kestrel.safety

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The three categories of private input (design spec, sections 12.2, 13.5 and 22.7.2), which one check names. */
class SensitiveInputTest {
    private fun field(hint: String? = null, viewId: String? = null, password: Boolean = false, dataSensitive: Boolean = false, editable: Boolean = true) =
        ScreenElement(
            key = "field", windowId = 1, bounds = IntRect(0, 0, 100, 40), editable = editable, focused = true, hint = hint,
            viewId = viewId, password = password, dataSensitive = dataSensitive,
        )

    @Test
    fun aPasswordACredentialsFieldByItsNamesAndADataSensitiveElementAreEachTheirKind() {
        assertEquals(SensitiveKind.PASSWORD, SensitiveInput.of(field(hint = "Name", password = true)))
        for (named in listOf(field(hint = "Card number"), field(hint = "CVV"), field(hint = "PIN"), field(viewId = "com.bank:id/otp_code"), field(hint = "Lozinka"))) {
            assertEquals(SensitiveKind.CREDENTIAL, SensitiveInput.of(named))
        }
        assertEquals(SensitiveKind.DATA_SENSITIVE, SensitiveInput.of(field(hint = "Note", dataSensitive = true)))
        assertEquals(SensitiveKind.DATA_SENSITIVE, SensitiveInput.of(field(dataSensitive = true, editable = false)))
        assertNull(SensitiveInput.of(field(hint = "Message")))
        // A button that names a code is no field of the credentials category.
        assertNull(SensitiveInput.of(field(hint = "Send code", editable = false)))
    }

    @Test
    fun theSafetyChecksCredentialsFieldsAreTheSameFields() {
        assertTrue(SensitiveInput.credentialField(field(hint = "Card number")))
        assertTrue(SensitiveInput.credentialField(field(password = true)))
        assertFalse(SensitiveInput.credentialField(field(hint = "Note", dataSensitive = true)))
        assertFalse(SensitiveInput.credentialField(field(hint = "Message")))
    }
}
