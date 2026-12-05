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

    // Spec 22.3.3: a memory entry's JSON string is read decoded, so escapes hide no card number.
    @Test
    fun aMemoryEntrysEscapedCardNumberDoesNotPass() {
        val card = "\\u0034\\u0031\\u0031\\u0031 1111 1111 1111"
        val result = WriteGate().check("memory/owner.md", "- card = \"$card\"\n".encodeToByteArray())

        assertTrue(result is GateResult.Secret)
        assertEquals(GateResult.Passes, WriteGate().check("memory/owner.md", "- card = \"blue\"\n".encodeToByteArray()))
    }

    // Spec 22.3.3: an escaped placeholder in a key is a placeholder.
    @Test
    fun aMemoryKeysEscapedPlaceholderDoesNotPass() {
        assertEquals(GateResult.Placeholder, WriteGate().check("memory/owner.md", "- \"\\u005BOTP_1]\" = x\n".encodeToByteArray()))
    }

    // Spec 22.3.3: a keyed entry whose JSON string no reader can decode fails closed, and so does a facts item that cannot be read.
    @Test
    fun anUndecodableEntryAndAnUnreadableFactsItemFailClosed() {
        assertEquals(GateResult.Undecodable, WriteGate().check("memory/owner.md", "- k = \"open\n".encodeToByteArray()))
        assertEquals(GateResult.Undecodable, WriteGate().check("memory/converted.facts", "not json".encodeToByteArray()))
        assertEquals(GateResult.Passes, WriteGate().check("memory/converted.facts", dev.kestrel.customization.memory.FactsFormat.write(emptyList())))
    }

    // Review: an entry longer than a prompt reads is decoded for the gate all the same, so its escapes hide no card number.
    @Test
    fun anOversizedEntrysEscapedSecretDoesNotPass() {
        val card = "\\u0034\\u0031\\u0031\\u0031 1111 1111 1111"
        val entry = "- card = \"$card ${"x".repeat(1_100)}\"\n"

        assertTrue(entry.length > dev.kestrel.customization.memory.EntryText.LIMIT)
        assertTrue(WriteGate().check("memory/owner.md", entry.encodeToByteArray()) is GateResult.Secret)
    }

    // Review: the same for an escaped placeholder in an oversized entry's key, and for one whose string does not decode.
    @Test
    fun anOversizedEntrysEscapedPlaceholderOrBrokenStringFailsClosed() {
        val key = "\"\\u005BOTP_1] ${"y".repeat(1_100)}\""

        assertEquals(GateResult.Placeholder, WriteGate().check("memory/owner.md", "- $key = x\n".encodeToByteArray()))
        assertEquals(GateResult.Undecodable, WriteGate().check("memory/owner.md", "- k = \"${"z".repeat(1_100)}\\q\"\n".encodeToByteArray()))
    }

    // Spec 22.3.3 (plan 8F): every string of routine.json, keys and values, is read decoded, and one that no reader can
    // decode fails closed.
    @Test
    fun aRoutinesDecodedStringsAreGated() {
        val card = "{\"format\": 1, \"name\": \"Card\", \"steps\": [{\"tool\": \"type_text\", \"text\": \"$ESCAPED_CARD\"}]}"
        val token = "ghp_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789".map { "\\u%04x".format(it.code) }.joinToString("")

        assertEquals(GateResult.Secret("CARD"), gate.check(routine, card.encodeToByteArray()))
        assertEquals(GateResult.Placeholder, gate.check(routine, "{\"format\": 1, \"name\": \"\\u005BOTP_1]\"}".encodeToByteArray()))
        assertEquals(GateResult.Secret("TOKEN"), gate.check(routine, "{\"format\": 1, \"$token\": 1}".encodeToByteArray()))
        assertEquals(GateResult.Undecodable, gate.check(routine, "{\"format\": 1, \"name\": \"a\\q\"}".encodeToByteArray()))
        assertEquals(GateResult.Passes, gate.check(routine, cleanRoutine.encodeToByteArray()))
    }

    // Plan 8F, "Changes to the design" 9: any JSON file of a skill folder is read decoded, as a plain copy's reader decodes it.
    @Test
    fun aSkillsOtherJsonFileIsReadDecoded() {
        val data = "{\"cards\": [\"$ESCAPED_CARD\"]}".encodeToByteArray()

        assertEquals(GateResult.Secret("CARD"), gate.check("skills/a/references/data.json", data))
        assertEquals(GateResult.Undecodable, gate.check("skills/a/references/data.json", "{\"a\": ".encodeToByteArray()))
    }

    // Fix 93 of plan 8F: a Markdown file's front matter is read decoded whatever the letter case of its extension, by the
    // one rule of a file's form that a prompt reads a skill's file by too.
    @Test
    fun aMarkdownFileInAnyCaseHasItsFrontMatterReadDecoded() {
        val notes = "---\ncard: \"$ESCAPED_CARD\"\n---\nNotes.\n".encodeToByteArray()

        assertEquals(GateResult.Secret("CARD"), gate.check("skills/a/references/NOTES.MD", notes))
    }

    private val cleanRoutine = "{\n  \"format\": 1,\n  \"name\": \"Viber late\",\n  \"phrasings\": [\"tell {contact} late\"],\n" +
        "  \"slots\": [{\"name\": \"contact\", \"type\": \"CONTACT\"}],\n  \"steps\": [\n    {\"tool\": \"back\"}\n  ],\n  \"created\": 1\n}\n"

    private val routine = "skills/viber-late/routine.json"
}
