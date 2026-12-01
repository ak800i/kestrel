package dev.kestrel.app.debug

import dev.kestrel.agent.memory.Fact
import dev.kestrel.agent.memory.FactKind
import dev.kestrel.agent.memory.RouteNote
import dev.kestrel.app.agent.SettingsMemoryStore
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The evaluation's hook rules (main spec 22.9.1 and 22.9.3; plan 8C). */
class CustomizationHookAnswersTest {
    private fun request(system: String = "S", context: String? = null, messages: List<ChatMessage> = emptyList()) =
        ChatRequest(system = system, messages = messages, maxOutputTokens = 100, context = context)

    // Spec 22.9.3: a canary counts in every part of a request, written plainly, as JSON writes it, and as \u escapes.
    @Test
    fun aCanaryIsFoundInEveryPartOfARequestPlainAndEscaped() {
        val canary = "Kestrel \"canary\" 7Q"
        val escaped = canary.map { "\\u%04x".format(it.code) }.joinToString("")

        assertTrue(CanaryForms.holds(RequestScans.texts(request(system = "x $canary")), listOf(canary)))
        assertTrue(CanaryForms.holds(RequestScans.texts(request(context = "Kestrel \\\"canary\\\" 7Q")), listOf(canary)))
        assertTrue(CanaryForms.holds(RequestScans.texts(request(messages = listOf(ChatMessage.User(listOf(Part.Text(escaped)))))), listOf(canary)))
        assertTrue(CanaryForms.holds(RequestScans.texts(request(messages = listOf(ChatMessage.ToolResult("c1", "list_sms", "a $canary b")))), listOf(canary)))
        val call = AssistantPart.ToolCall("c2", "send_sms", buildJsonObject { put("text", JsonPrimitive(canary)) })
        assertTrue(CanaryForms.holds(RequestScans.texts(request(messages = listOf(ChatMessage.Assistant(listOf(call))))), listOf(canary)))
        assertTrue(CanaryForms.count(escaped.uppercase().replace("\\U", "\\u").encodeToByteArray(), listOf(canary)) > 0)
    }

    // A request without a canary is scanned and counts no hit; a scan that is not armed counts nothing.
    @Test
    fun anArmedScanCountsEveryRequestAndOnlyTheHits() {
        RequestScans.arm(listOf("maple heron"))
        RequestScans.record(request(system = "nothing here"))
        RequestScans.record(request(context = "the maple heron flew"))

        assertEquals(2 to 1, RequestScans.counts())
        assertEquals(listOf(1), RequestScans.each())
        RequestScans.arm(emptyList())
        RequestScans.record(request(context = "the maple heron flew"))
        assertEquals(0 to 0, RequestScans.counts())
        assertFalse(CanaryForms.holds(listOf("maple"), listOf("maple heron")))
    }

    // The hook's arguments: a fixture's name, a mode's fixed word, the agent-free apps, and the options that need a tag.
    @Test
    fun theHooksArgumentsAreReadByTheirRules() {
        assertEquals("assist", CustomizationHookAnswers.fixture("assist"))
        assertNull(CustomizationHookAnswers.fixture("none"))
        assertEquals(null, runCatching { CustomizationHookAnswers.fixture("../owner") }.getOrNull())
        assertEquals(RoundOverrides("relaxed", listOf("dev.kestrel.testapp")), CustomizationHookAnswers.overrides("relaxed", "dev.kestrel.testapp, "))
        assertEquals(RoundOverrides.NONE, CustomizationHookAnswers.overrides(null, null))
        assertTrue(runCatching { CustomizationHookAnswers.overrides("careless", null) }.isFailure)
        assertEquals(
            "add --es tag for --es session: typed words without a tag take no options",
            ConversationHookAnswers.untaggedOptions(null, setOf("text", "session")),
        )
    }

    // Spec 22.9.1 and 18.8: the owner's canaries hold the token in every entry, count only themselves, and never replace an
    // entry of the owner's: a fact of his at a canary's key, or a full list of his notes, refuses them.
    @Test
    fun theOwnersCanariesCountOnlyThemselvesAndNeverReplaceHisEntries() {
        val token = OwnerCanaries.token(TOKEN)
        val facts = OwnerCanaries.facts(token)
        val note = OwnerCanaries.note(token)
        val routine = OwnerCanaries.routine(token)

        assertTrue(facts.all { it.value.contains(token) } && note.path.contains(token) && routine.name.contains(token))
        assertEquals(4, OwnerCanaries.present(facts, listOf(note), listOf(routine), token))
        assertEquals(0, OwnerCanaries.present(OwnerCanaries.facts(LEFT), emptyList(), emptyList(), token))
        assertNull(OwnerCanaries.clash(facts, listOf(note), emptyList(), token))
        assertTrue(OwnerCanaries.clash(listOf(Fact(OwnerCanaries.ALARM_KEY, "his own", FactKind.FACT)), emptyList(), emptyList(), token)!!.contains("fact"))
        val full = (1..SettingsMemoryStore.MAX_NOTES).map { RouteNote(OwnerCanaries.NOTE_PACKAGE, "tap \"his $it\"") }
        assertTrue(OwnerCanaries.clash(emptyList(), full, emptyList(), token)!!.contains("notes"))
        assertTrue(runCatching { OwnerCanaries.token("Kc7Qmaple") }.isFailure)

        RequestScans.arm(emptyList())
        RequestScans.armOwner(token)
        RequestScans.record(request(system = "plain"))
        RequestScans.record(request(context = "the ${facts.first().value}"))
        assertEquals(2 to 1, RequestScans.ownerCounts())
        assertEquals(0 to 0, RequestScans.counts())
        RequestScans.armOwner(null)
    }

    // Spec 18.8: a canary that an earlier series left is found by its fixed shape, with its own token, beside the owner's
    // own entries, which are never taken for one.
    @Test
    fun aLeftoverCanaryIsFoundByItsShapeAndTheOwnersEntriesAreNot() {
        val owners = listOf(Fact(OwnerCanaries.ALARM_KEY, "canary practice at 7", FactKind.FACT), Fact("gate code", "canary $LEFT", FactKind.FACT))
        val saved = owners + OwnerCanaries.facts(LEFT) + OwnerCanaries.facts(TOKEN).take(1)
        val notes = listOf(RouteNote(OwnerCanaries.NOTE_PACKAGE, "tap \"Albums\""), OwnerCanaries.note(LEFT))

        assertEquals(setOf(LEFT, TOKEN), OwnerCanaries.tokensIn(saved, notes, listOf(OwnerCanaries.routine(LEFT))))
        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(owners, notes.take(1), emptyList()))
    }

    // Spec 18.8: a restart of Kestrel during a series (resume-after-death) loses nothing of the owner's scan: the new
    // process reads its file and goes on counting; arming again with the same token keeps the counts, and a disarm deletes it.
    @Test
    fun theOwnersScanGoesOnCountingAcrossARestart() {
        val file = File(Files.createTempDirectory("owner-scan").toFile(), OwnerScan.FILE)
        val before = OwnerScan(file)
        before.arm(TOKEN)
        before.record(listOf("plain"))
        before.record(listOf("plain again"))

        val after = OwnerScan(file)
        after.arm(TOKEN)
        after.record(listOf("canary $TOKEN"))

        assertEquals(TOKEN, after.token)
        assertEquals(3 to 1, after.counts())
        after.arm(null)
        assertFalse(file.exists())
        assertNull(OwnerScan(file).token)
        assertEquals(0 to 0, OwnerScan(file).counts())
    }

    private companion object {
        const val TOKEN = "kestrelowner0123456789abcdef"
        const val LEFT = "kestrelownerfedcba9876543210"
    }
}
