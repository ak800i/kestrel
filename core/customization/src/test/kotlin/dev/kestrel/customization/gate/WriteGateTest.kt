package dev.kestrel.customization.gate

import org.junit.Assert.assertEquals
import org.junit.Test

/** The write gate (main spec 22.3.3; plan 8C): the source and every decoded value, by the redactor of section 12.6. */
class WriteGateTest {
    private val gate = WriteGate()
    private fun check(text: String) = gate.check(PATH, text.encodeToByteArray())

    @Test
    fun aFileWithoutSecretsPassesAndHiddenCharactersAloneDoNotStopIt() {
        assertEquals(GateResult.Passes, check("---\ndescription: Trips.\n---\nBook with Ana, +381 64 123 4567, ana@example.com.\n"))
        assertEquals(GateResult.Passes, check("Use\u200B Saved Messages.\n"))
    }

    @Test
    fun bytesThatAreNoTextNeverPass() {
        assertEquals(GateResult.NotText, gate.check(PATH, byteArrayOf(0x48, 0xC3.toByte(), 0x28)))
        assertEquals(GateResult.NotText, check("a\u0000b"))
    }

    // Spec 22.3.3: a card number in plain text, and one written as \u escapes in a double-quoted scalar, which only the
    // decoded reading sees.
    @Test
    fun aSecretInTheSourceOrInADecodedValueKeepsTheFilePrivate() {
        assertEquals(GateResult.Secret("CARD"), check("Pay with 4111 1111 1111 1111.\n"))
        val escaped = "4111 1111 1111 1111".map { "\\u%04x".format(it.code) }.joinToString("")
        assertEquals(GateResult.Secret("CARD"), check("---\ndescription: \"$escaped\"\n---\nx\n"))
        assertEquals(GateResult.Secret("OTP"), check("Your verification code is 483920\n"))
    }

    @Test
    fun aPlaceholderInTheSourceOrDecodedNeverPasses() {
        assertEquals(GateResult.Placeholder, check("Type [OTP_1] there.\n"))
        assertEquals(GateResult.Placeholder, check("---\ndescription: \"\\u005BOTP_1]\"\n---\nx\n"))
    }

    private companion object {
        const val PATH = "instructions/travel.instructions.md"
    }
}
