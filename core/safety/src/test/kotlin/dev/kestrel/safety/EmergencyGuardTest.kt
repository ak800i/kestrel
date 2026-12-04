package dev.kestrel.safety

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure parts of the emergency guard, which `:app`'s instant commands and the agent share (design D13 of sub-project 5). */
class EmergencyGuardTest {
    @Test
    fun r1NamesEmergencyAndSosButNeverKestrelsOwnWindows() {
        val screen = TestScreen("com.android.systemui")
        screen.add(1800, "Emergency call")
        screen.add(1700, null, id = "sosButton", description = null)
        screen.add(1600, "Emergency", packageName = "dev.kestrel")
        screen.add(1500, "Emergent design")
        val snapshot = screen.snapshot()

        assertTrue(EmergencyGuard.emergencyNamed(snapshot, 0))
        assertTrue(EmergencyGuard.emergencyNamed(snapshot, 1))
        assertFalse(EmergencyGuard.emergencyNamed(snapshot, 2))
        assertFalse(EmergencyGuard.emergencyNamed(snapshot, 3))
    }

    @Test
    fun aNumberFieldAndItsDeleteKey() {
        val screen = TestScreen("com.google.android.dialer")
        screen.add(200, null, id = "digits", editable = false, clickable = false, text = "112")
        screen.add(200, null, editable = true, hint = "Search contacts", text = "Ana")
        screen.add(1800, "Delete", clickable = true)
        val snapshot = screen.snapshot()

        assertTrue(EmergencyGuard.isNumberField(snapshot.elements[0]))
        assertTrue(EmergencyGuard.showsNumber(snapshot.elements[0], "112"))
        assertFalse(EmergencyGuard.showsNumber(snapshot.elements[1], "Ana"))
        assertTrue(EmergencyGuard.isDeleteKey(snapshot.elements[2]))
        // Re-check of the second safety fix, M5: the digits that the number reading knows, by code point, and full-width signs.
        assertTrue(EmergencyGuard.showsNumber(snapshot.elements[1], "\uD835\uDFCF\uD835\uDFCF\uD835\uDFD0"))
        assertTrue(EmergencyGuard.showsNumber(snapshot.elements[1], "\uFF0A\uFF03"))
        assertTrue(EmergencyGuard.showsNumber(snapshot.elements[1], "\u0661\u0661\u0662"))
        assertTrue(EmergencyGuard.showsEmergencyNumber(snapshot.elements[0]) { it == "112" })
    }

    // Design D13 of sub-project 6: a model reads "Emer\u02C6gency" as "Emergency", and so does R1.
    @Test
    fun datamarkingsMarkInsideAWordHidesNoEmergency() {
        val screen = TestScreen("com.android.systemui")
        screen.add(1800, "Emer\u02C6gency call")
        screen.add(1700, null, id = "s\u02C6os_call", description = null)

        assertTrue(EmergencyGuard.emergencyNamed(screen.snapshot(), 0))
        assertTrue(EmergencyGuard.emergencyNamed(screen.snapshot(), 1))
        assertTrue(EmergencyGuard.namesEmergency("S\u02C6OS"))
    }

    @Test
    fun datamarkingsMarkInsideANameOrAViewIdHidesNoDeleteKey() {
        val screen = TestScreen("com.google.android.dialer")
        screen.add(1800, "De\u02C6lete", clickable = true)
        screen.add(1900, null, id = "delete\u02C6Button", clickable = false)
        val snapshot = screen.snapshot()

        assertTrue(EmergencyGuard.isDeleteKey(snapshot.elements[0]))
        assertTrue(EmergencyGuard.isDeleteKey(snapshot.elements[1]))
    }

    @Test
    fun onlyALongNumberThatAndroidCallsNoEmergencyMayBeDialled() {
        val emergency = EmergencyNumbers { digits ->
            if (digits == "0601234567") {
                false
            } else if (digits == "999") {
                null
            } else {
                true
            }
        }

        assertTrue(EmergencyGuard.telAllowed("060 123 4567", emergency))
        assertFalse(EmergencyGuard.telAllowed("112", emergency))
        assertFalse(EmergencyGuard.telAllowed("999", emergency))
        assertFalse(EmergencyGuard.telAllowed("*#06#", emergency))
        assertFalse(EmergencyGuard.telAllowed("Ana", emergency))
        assertTrue(EmergencyGuard.mayCall("0601234567") { false })
        assertFalse(EmergencyGuard.mayCall("0601234567") { null })
        assertFalse(EmergencyGuard.mayCall("08:15") { false })
    }

    // The emergency number investigation: a number is read as Android's call path reads it, and Android's check gets ASCII.
    @Test
    fun anEmergencyNumberWithHiddenCharactersSpacesDashesOrOtherDigitsIsOne() {
        val asked = mutableListOf<String>()
        val emergency: (String) -> Boolean? = { asked += it; it == "112" }
        val shown = listOf(
            "112", "\u202A112\u202C", "\u2066112\u2069", "112\u200E", "1\u200B12", "\uFEFF112", "1\u206012", "1\u00AD12",
            "1\u20111\u20122", "11\u20132", "11\u22122", "11\u202F2", "11\u20092", "11\u20072", "11\u30002", "11\u20022",
            "\u0661\u0661\u0662", "\u06F1\u06F1\u06F2", "\uFF11\uFF11\uFF12", "\u0967\u0967\u0968", "1\u02C612",
            "1\uFE0F\u20E31\uFE0F\u20E32\uFE0F\u20E3", "1\u03321\u03322\u0332", "11 \u03322",
        )
        for (text in shown) {
            val screen = TestScreen("com.google.android.dialer")
            screen.add(300, text)

            assertTrue(text, EmergencyGuard.showsEmergencyNumber(screen.snapshot().elements[0], emergency))
            assertTrue(text, EmergencyGuard.emergencyNumber(text, emergency))
        }
        assertTrue(asked.all { it == "112" })
        for (text in listOf("08:15", "17 Nov", "Ana 112", "11a2")) assertFalse(text, EmergencyGuard.emergencyNumber(text) { true })
    }

    @Test
    fun aTelLinkInOtherDigitsOrWithHiddenCharactersIsReadAsItsAsciiNumber() {
        val emergency = EmergencyNumbers { digits -> digits == "112" || digits == "10111" }

        assertFalse(EmergencyGuard.telAllowed("\u0661\u0661\u0662", emergency))
        assertFalse(EmergencyGuard.telAllowed("1\u200B12", emergency))
        assertFalse(EmergencyGuard.telAllowed("11a2", emergency))
        assertFalse(EmergencyGuard.telAllowed("\u0661\u0660\u0661\u0661\u0661", emergency))
        assertTrue(EmergencyGuard.telAllowed("\u0660\u0666\u0660\u0661\u0662\u0663\u0664\u0665\u0666\u0667", emergency))
    }

    @Test
    fun r1ReadsAWordWithAHiddenCharacterInsideAsTheModelDoes() {
        for (hidden in listOf("\u200B", "\u2060", "\u202E", "\uDB40\uDC41", "\u0007", "\uE000")) {
            assertTrue(hidden, EmergencyGuard.namesEmergency("Emer${hidden}gency call"))
        }
    }
}
