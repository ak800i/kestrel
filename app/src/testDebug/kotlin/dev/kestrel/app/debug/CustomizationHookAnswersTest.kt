package dev.kestrel.app.debug

import dev.kestrel.agent.memory.Fact
import dev.kestrel.agent.memory.FactKind
import dev.kestrel.agent.memory.RouteNote
import dev.kestrel.agent.memory.Routine
import dev.kestrel.app.agent.MemoryEntries
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.agent.SettingsMemoryStore
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyFactKind
import dev.kestrel.customization.conversion.StoreCounts
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.LeftOut
import dev.kestrel.customization.transfer.LeftOutReason
import dev.kestrel.privacy.settings.StoredSetting
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
        // An export's scan names each armed canary in its order, so that a clean file's canary must be there and a secret not.
        assertEquals(listOf(0, 1), CanaryForms.each("a plain $canary".encodeToByteArray(), listOf("4111 1111 1111 1111", canary)))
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
        val ours = OwnerCanaries.with(EMPTY, token, now = 5)
        val facts = OwnerCanaries.facts(token)

        assertTrue(facts.all { it.value.contains(token) } && OwnerCanaries.note(token).path.contains(token) && OwnerCanaries.routine(token).name.contains(token))
        assertEquals(4, OwnerCanaries.present(ours, token))
        assertEquals(0, OwnerCanaries.present(OwnerCanaries.with(EMPTY, LEFT, now = 5), token))
        assertNull(OwnerCanaries.clash(ours, token))
        assertTrue(OwnerCanaries.clash(EMPTY.copy(facts = listOf(Fact(OwnerCanaries.ALARM_KEY, "his own", FactKind.FACT))), token)!!.contains("fact"))
        val full = (1..SettingsMemoryStore.MAX_NOTES).map { RouteNote(OwnerCanaries.NOTE_PACKAGE, "tap \"his $it\"") }
        assertTrue(OwnerCanaries.clash(EMPTY.copy(notes = mapOf(OwnerCanaries.NOTE_PACKAGE to full)), token)!!.contains("notes"))
        assertTrue(runCatching { OwnerCanaries.token("Kc7Qmaple") }.isFailure)

        val installed = RequestScans.owner
        try {
            RequestScans.arm(emptyList())
            RequestScans.owner = OwnerScan(null).also { it.arm(token, now = 5) }
            RequestScans.record(request(system = "plain"))
            RequestScans.record(request(context = "the ${facts.first().value}"))
            assertEquals(2 to 1, RequestScans.ownerCounts())
            assertEquals(0 to 0, RequestScans.counts())
        } finally {
            RequestScans.owner = installed
        }
    }

    // Spec 18.8: a canary that an earlier series left is found by its fixed shape, with its own token, beside the owner's
    // own entries, which are never taken for one.
    @Test
    fun aLeftoverCanaryIsFoundByItsShapeAndTheOwnersEntriesAreNot() {
        val owners = MemoryEntries(
            listOf(Fact(OwnerCanaries.ALARM_KEY, "canary practice at 7", FactKind.FACT), Fact("gate code", "canary $LEFT", FactKind.FACT)),
            mapOf(OwnerCanaries.NOTE_PACKAGE to listOf(RouteNote(OwnerCanaries.NOTE_PACKAGE, "tap \"Albums\""))),
            emptyList(),
        )
        val both = OwnerCanaries.with(OwnerCanaries.with(owners, LEFT, now = 1), TOKEN, now = 2)

        assertEquals(setOf(LEFT, TOKEN), OwnerCanaries.tokensIn(both))
        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(owners))
        assertEquals(owners, OwnerCanaries.without(both, keep = null))
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(OwnerCanaries.without(both, keep = TOKEN)))
    }

    // Spec 18.8: a restart of Kestrel during a series (resume-after-death) loses nothing of the owner's scan: the new
    // process reads its file and goes on counting; arming again with the same token keeps the counts, and a disarm deletes it.
    @Test
    fun theOwnersScanGoesOnCountingAcrossARestart() {
        val file = File(Files.createTempDirectory("owner-scan").toFile(), OwnerScan.FILE)
        val before = OwnerScan(file)
        before.arm(TOKEN, now = 1)
        before.record(listOf("plain"))
        before.record(listOf("plain again"))

        val after = OwnerScan(file)
        after.arm(TOKEN, now = 2)
        after.record(listOf("canary $TOKEN"))

        assertEquals(TOKEN, after.token)
        assertEquals(3 to 1, after.counts())
        assertTrue(after.reliable)
        // The lease that the second arm renewed is in the file too.
        assertFalse(OwnerScan(file).expired(2 + OwnerCanaries.LEASE_MILLIS - 1))
        assertTrue(OwnerScan(file).expired(2 + OwnerCanaries.LEASE_MILLIS))
        after.disarm()
        assertFalse(file.exists())
        assertNull(OwnerScan(file).token)
        assertEquals(0 to 0, OwnerScan(file).counts())
    }

    // Review I2 of plan 8C's Task 12: the canaries take an entry for the same by the memory store's own rule, so an owner's
    // fact, alias or routine that the store would replace with a canary refuses the set, and nothing is written or armed.
    @Test
    fun anEntryThatTheStoreTakesForACanarysRefusesTheSetAndNothingChanges() = runTest {
        val owners = listOf(
            MemoryEntries(listOf(Fact("Tomorrow  Morning", "the gym", FactKind.FACT)), emptyMap(), emptyList()),
            MemoryEntries(listOf(Fact("5 Minute-Timer", "the tea", FactKind.ALIAS)), emptyMap(), emptyList()),
            MemoryEntries(emptyList(), emptyMap(), listOf(Routine("Canary  $TOKEN", listOf("good night"), emptyList(), emptyList()))),
            MemoryEntries(emptyList(), emptyMap(), listOf(Routine("dark", listOf("Turn on dark mode!"), emptyList(), emptyList()))),
            // Review N2 of the re-check: a routine that the canary's request would match by the matcher's rule, not only
            // by the same words, which RoutineMatcher.match would find beside the canary routine and run neither.
            MemoryEntries(emptyList(), emptyMap(), listOf(Routine("switch", listOf("good night", "turn on {setting}"), emptyList(), emptyList()))),
        )
        for (entries in owners) {
            val memory = memoryWith(entries)
            val scan = OwnerScan(null)

            assertThrows(OwnerCanaries.Clash::class.java) { runBlocking { OwnerCanaries.set(memory, scan, TOKEN, now = 9) } }

            assertEquals(entries, memory.entries())
            assertNull(scan.token)
        }
    }

    // Review I3 and I4 of plan 8C's Task 12: a set removes the canaries that an interrupted series left and arms its scan in
    // the same change; the start's removal keeps the armed series' canaries and the owner's own entries; a clear needs no
    // token, takes every canary out and disarms the scan.
    @Test
    fun theStartKeepsTheArmedSeriesAndAClearTakesEveryCanaryWithoutItsToken() = runTest {
        val owners = MemoryEntries(listOf(Fact("gate code", "blue")), mapOf(OwnerCanaries.NOTE_PACKAGE to listOf(RouteNote(OwnerCanaries.NOTE_PACKAGE, "tap \"Albums\""))), emptyList())
        val memory = memoryWith(OwnerCanaries.with(owners, LEFT, now = 1))
        val scan = OwnerScan(null)

        assertEquals(4, OwnerCanaries.set(memory, scan, TOKEN, now = 2))
        assertEquals(TOKEN, scan.token)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(memory.entries()))
        memory.changeEntries { OwnerCanaries.with(it, LEFT, now = 3) to Unit }
        OwnerCanaries.removeLeftovers(memory, scan, now = 3)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(memory.entries()))

        assertEquals(4, OwnerCanaries.clear(memory, scan))

        assertEquals(owners, memory.entries())
        assertNull(scan.token)
        memory.changeEntries { OwnerCanaries.with(it, LEFT, now = 4) to Unit }
        OwnerCanaries.removeLeftovers(memory, scan, now = 4)
        assertEquals(owners, memory.entries())
    }

    // Review N1 of the re-check of plan 8C's Task 12: the canaries hold a lease that their series renews before each run;
    // a series that never comes back, without any new series, leaves them for the lease and at most a minute more, and
    // the owner's own entries stay as they were.
    @Test
    fun theOwnersCanariesGoWhenTheirSeriesDoesNotRenewTheirLease() = runTest {
        val owners = MemoryEntries(listOf(Fact("gate code", "blue")), emptyMap(), emptyList())
        val memory = memoryWith(owners)
        val scan = OwnerScan(null)
        val clock = { START + testScheduler.currentTime }
        assertEquals(4, OwnerCanaries.set(memory, scan, TOKEN, clock()))
        backgroundScope.launch { OwnerCanaries.keepLease(memory, scan, clock) { throw it } }
        runCurrent()
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(memory.entries()))

        advanceTimeBy(OwnerCanaries.LEASE_MILLIS / 2)
        assertTrue(OwnerCanaries.renew(scan, TOKEN, clock()))
        advanceTimeBy(OwnerCanaries.LEASE_MILLIS - 1)
        runCurrent()
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(memory.entries()))
        advanceTimeBy(OwnerCanaries.CHECK_MILLIS + 1)
        runCurrent()

        assertEquals(owners, memory.entries())
        assertNull(scan.token)
        assertFalse(OwnerCanaries.renew(scan, TOKEN, clock()))
    }

    // The start of a Kestrel whose scan's lease ran out while it was not running takes the canaries out and disarms it.
    @Test
    fun aStartAfterTheLeaseRanOutTakesTheCanariesOut() = runTest {
        val owners = MemoryEntries(listOf(Fact("gate code", "blue")), emptyMap(), emptyList())
        val memory = memoryWith(owners)
        val file = File(Files.createTempDirectory("owner-scan").toFile(), OwnerScan.FILE)
        OwnerCanaries.set(memory, OwnerScan(file), TOKEN, now = START)

        val restarted = OwnerScan(file)
        OwnerCanaries.removeLeftovers(memory, restarted, now = START + OwnerCanaries.LEASE_MILLIS - 1)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(memory.entries()))
        OwnerCanaries.removeLeftovers(memory, restarted, now = START + OwnerCanaries.LEASE_MILLIS)

        assertEquals(owners, memory.entries())
        assertNull(restarted.token)
        assertFalse(file.exists())
    }

    // Review M5 of plan 8C's Task 12: the scan writes its file before it changes; a write that fails never fails the
    // round's request, which is still counted, but it is reported and the scan says that it can no longer be trusted.
    @Test
    fun aFailedWriteOfTheOwnersScanNeverFailsTheRoundAndMarksItUnreliable() {
        val file = File(Files.createTempDirectory("owner-scan").toFile(), OwnerScan.FILE)
        val reported = mutableListOf<Throwable>()
        val scan = OwnerScan(file) { reported += it }
        scan.arm(TOKEN, now = 1)
        File(file.path + ".new").mkdirs()

        scan.record(listOf("canary $TOKEN"))

        assertEquals(1, reported.size)
        assertFalse(scan.reliable)
        assertEquals(1 to 1, scan.counts())
        assertTrue(runCatching { scan.arm(LEFT, now = 2) }.isFailure)
        assertEquals(TOKEN, scan.token)
        // Review N3 of the re-check: the file goes, so that a restart cannot read its older counts as whole; it finds the
        // scan disarmed, which takes the canaries out and leaves the series no request to prove anything with.
        assertFalse(file.exists())
        assertNull(OwnerScan(file).token)
    }

    // Plan 8D: a session's folder by fixed words, its pending candidates by their fingerprints' prefixes, never a path.
    @Test
    fun aSessionsFolderIsAnsweredByFixedWordsAndPrefixes() {
        assertEquals("pick=chosen state=ready", CustomizationHookAnswers.folderState("chosen", FolderState.READY))
        assertEquals("pick=refused:disjoint state=none", CustomizationHookAnswers.folderState("refused:disjoint", FolderState.NONE))
        assertEquals("pending=2 fingerprints=0123456789ab,ba9876543210", CustomizationHookAnswers.pending(listOf("0123456789abcdef" + "0".repeat(48), "ba9876543210ffff" + "0".repeat(48))))
        assertEquals("pending=0 fingerprints=none", CustomizationHookAnswers.pending(emptyList()))
    }

    // Plan 8D: an import of the session answers what it staged and the reasons of what it left out, by their fixed words.
    @Test
    fun anImportIsAnsweredByCountsAndReasons() {
        val read = ImportRead(listOf(StagedFile("instructions/a.instructions.md", ByteArray(1))), listOf(LeftOut("../x", LeftOutReason.UNSAFE), LeftOut("b", LeftOutReason.TOO_LARGE)))

        assertEquals("staged=1 leftOut=2 reasons=unsafe,too-large", CustomizationHookAnswers.imported(read, staged = 1))
    }

    // Plan 8D: a close whose folder steps were skipped keeps the session and names the steps.
    @Test
    fun aPartialCloseNamesItsSkippedSteps() {
        assertEquals("closed=yes", CustomizationHookAnswers.closed(SessionClose.Closed))
        assertEquals("closed=no", CustomizationHookAnswers.closed(SessionClose.NotThere))
        assertEquals("closed=partial skipped=folder,grant", CustomizationHookAnswers.closed(SessionClose.Partial(listOf("folder", "grant"))))
    }

    private fun memoryWith(entries: MemoryEntries): SettingsMemoryStore = runBlocking {
        SettingsMemoryStore(MemorySettings.store(), { _, _ -> false }, { _, _ -> }).also { memory -> memory.changeEntries { entries to Unit } }
    }

    // Plan 8E: the conversion's state is counts and fixed words only; the old keys are counted by kind, or named unreadable.
    @Test
    fun theConversionsStateIsCountsOnly() {
        val answer = CustomizationHookAnswers.conversionState(
            StoredSetting.Value(
                listOf(
                    ConvertedDomain("facts", mapOf("facts" to 2, "aliases" to 1)),
                    ConvertedDomain("route-notes", mapOf("notes" to 5, "lines" to 3, "merged" to 0, "waiting" to 1, "apps" to 2, "unusable" to 0)),
                ),
            ),
            StoreCounts(3, 4, 1, 3),
            LegacyCounts(StoredSetting.Absent, StoredSetting.Absent),
        )

        assertEquals("converted=facts,route-notes read=2,1,5,3,0,1,2,0 store=3,4,1,3 legacy=0,0,0", answer)
        assertEquals(
            "converted=none read=0,0,0,0,0,0,0,0 store=0,0,0,0 legacy=3,1,unreadable",
            CustomizationHookAnswers.conversionState(
                StoredSetting.Absent, StoreCounts(0, 0, 0, 0),
                LegacyCounts(
                    StoredSetting.Value(listOf(LegacyFact("a", "b"), LegacyFact("c", "d"), LegacyFact("e", "f"), LegacyFact("g", "h", LegacyFactKind.ALIAS))),
                    StoredSetting.Unreadable(StoredSetting.Reason.AUTHENTICATION),
                ),
            ),
        )
        // A marker that fails its check is named apart from an absent one (review round 2), never read as "none".
        assertEquals(
            "converted=unreadable read=0,0,0,0,0,0,0,0 store=0,0,0,0 legacy=0,0,0",
            CustomizationHookAnswers.conversionState(
                StoredSetting.Unreadable(StoredSetting.Reason.FORMAT), StoreCounts(0, 0, 0, 0), LegacyCounts(StoredSetting.Absent, StoredSetting.Absent),
            ),
        )
    }

    private companion object {
        const val TOKEN = "kestrelowner0123456789abcdef"
        const val LEFT = "kestrelownerfedcba9876543210"
        const val START = 1_000_000L
        val EMPTY = MemoryEntries(emptyList(), emptyMap(), emptyList())
    }
}
