package dev.kestrel.customization.gate

import dev.kestrel.customization.format.FrontMatter
import dev.kestrel.customization.format.FrontMatterRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        // The model reads it without its hidden character, as Kestrel's own placeholder.
        assertEquals(GateResult.Placeholder, check("Type [OTP\u200B_1] there.\n"))
    }

    // Kestrel's refusals of a front matter are rules for its prompts; a lenient reader still decodes every value.
    @Test
    fun aSecretBehindAFrontMatterThatKestrelRefusesStillKeepsTheFilePrivate() {
        val card = "\"$ESCAPED_CARD\""
        val refused = listOf(
            "---\nname: a\nname: b\ndescription: $card\n---\nx\n",
            "---\nmetadata:\n  a:\n    b: $card\n---\nx\n",
            "---\nname: &n a\ndescription: $card\n---\nx\n",
            "---\ndescription: !custom $card\n---\nx\n",
            "---\n1: $card\n---\nx\n",
            "---\npadding: \"${"x".repeat(17 * 1024)}\"\ndescription: $card\n---\nx\n",
        )
        for (text in refused) {
            assertTrue(FrontMatter.read(text) is FrontMatterRead.Refused)
            assertEquals(GateResult.Secret("CARD"), check(text))
        }
    }

    @Test
    fun aFrontMatterThatNoReaderCanDecodeNeverPasses() {
        assertEquals(GateResult.Undecodable, check("---\na: [1,\n---\nx\n"))
        assertEquals(GateResult.Undecodable, check("---\na: \"\\q\"\n---\nx\n"))
    }

    // The decoded front matter is read as one text: each entry's key beside its value, a list's items side by side, and
    // a number as the digits that a reader decodes.
    @Test
    fun aSecretSplitOverSeveralValuesOrWrittenAsANumberIsFound() {
        val code = "483920".map { "\\u%04x".format(it.code) }.joinToString("")
        assertEquals(GateResult.Secret("OTP"), check("---\ncode: \"$code\"\n---\nx\n"))
        val half = "\\u0034111 1111"
        assertEquals(GateResult.Secret("CARD"), check("---\ncards:\n  - \"$half\"\n  - \"1111 1111\"\n---\nx\n"))
        assertEquals(GateResult.Secret("CARD"), check("---\nn: 0x${4111111111111111L.toString(16)}\n---\nx\n"))
        assertEquals(GateResult.Secret("CARD"), check("---\nn: 4.111111111111111e15\n---\nx\n"))
    }

    private companion object {
        const val PATH = "instructions/travel.instructions.md"
        val ESCAPED_CARD = "4111 1111 1111 1111".map { "\\u%04x".format(it.code) }.joinToString("")
    }
}
