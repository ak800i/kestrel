package dev.kestrel.app.debug

import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.SuggestionKind
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.port.ProviderSearch
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.customization.JsonSettingsTables
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.app.customization.RecentContactsStore
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.SettingsLegacyMemory
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyFactKind
import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.conversion.StoreCounts
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.Replays
import dev.kestrel.customization.store.RoutineOff
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.LeftOut
import dev.kestrel.customization.transfer.LeftOutReason
import dev.kestrel.privacy.settings.StoredSetting
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchReply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    // D55: a web search's words leave the phone as a request's do.
    @Test
    fun aWebSearchsWordsAreScanned() = runTest {
        val model = object : ModelPort by ScriptedModel(emptyList()) {
            override suspend fun webSearch() = ProviderSearch { _, _ -> WebSearchReply(WebSearchOutcome.Found(emptyList())) }
        }
        RequestScans.arm(listOf("maple heron"))
        try {
            RequestScans.watch(model).webSearch()!!.search("where does the maple heron live", "task-1")

            assertEquals(1 to 1, RequestScans.counts())
        } finally {
            RequestScans.arm(emptyList())
        }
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
        assertEquals(RoundOverrides(network = NetworkAccess.FULL), CustomizationHookAnswers.overrides(null, null, network = "full"))
        assertEquals(RoundOverrides(network = NetworkAccess.RESTRICTED), CustomizationHookAnswers.overrides(null, null, network = "restricted"))
        assertTrue(runCatching { CustomizationHookAnswers.overrides(null, null, network = "FULL") }.isFailure)
        assertEquals(listOf("none", "evaluation"), listOf(false, true).map { CustomizationHookAnswers.filesWord(CustomizationHookAnswers.overrides(null, null, files = it)) })
        assertEquals(listOf("owner", "restricted", "full"), listOf(null, NetworkAccess.RESTRICTED, NetworkAccess.FULL).map(CustomizationHookAnswers::networkWord))
        assertEquals(
            "add --es tag for --es session: typed words without a tag take no options",
            ConversationHookAnswers.untaggedOptions(null, setOf("text", "session")),
        )
    }

    // Plan 8E: the owner's canaries are items of his store by their fixed paths, and only a canary's shape is taken for one.
    @Test
    fun theCanariesPathsHoldTheirTokenAndNothingElseIsTakenForOne() {
        val token = "kestrelowner0123456789abcdef"

        assertEquals("memory/canary-$token.md", OwnerCanaries.memoryPath(token))
        assertEquals("instructions/canary-$token.instructions.md", OwnerCanaries.routesPath(token))
        assertEquals("skills/canary-$token/routine.json", OwnerCanaries.routinePath(token))
        assertEquals(token, OwnerCanaries.tokenOfPath(OwnerCanaries.memoryPath(token)))
        assertEquals(token, OwnerCanaries.tokenOfPath(OwnerCanaries.routesPath(token)))
        assertEquals(token, OwnerCanaries.tokenOfPath(OwnerCanaries.routinePath(token)))
        assertEquals(null, OwnerCanaries.tokenOfPath("memory/owner.md"))
        assertEquals(null, OwnerCanaries.tokenOfPath("memory/canary-kestrelownerXYZ.md"))
        assertEquals(null, OwnerCanaries.tokenOfPath("skills/canary-$token/SKILL.md"))
    }

    // Spec 22.9.1 and 18.8 (plans 8E and 8F): the owner's canaries hold the token in each of their entries and count only
    // themselves: a set writes the fact's and alias's item, the route's item and the routine's item, all private; the
    // owner's own item keeps its revision, and a remove takes exactly the canaries out again.
    @Test
    fun theOwnersCanariesCountOnlyThemselvesAndNeverReplaceHisEntries() = runTest {
        val token = OwnerCanaries.token(TOKEN)
        val owner = owner(memory = "- gate code = blue\n")
        val before = owner.state()
        val scan = OwnerScan(null)

        assertEquals(4, OwnerCanaries.set(owner.store, scan, token, now = 5))

        val canaries = owner.store.view().items.filter { OwnerCanaries.tokenOfPath(it.path) == token }
        assertEquals(setOf(OwnerCanaries.memoryPath(token), OwnerCanaries.routesPath(token), OwnerCanaries.routinePath(token)), canaries.map { it.path }.toSet())
        assertTrue(canaries.all { it.private })
        assertEquals(
            listOf(MemoryEntry.Fact(OwnerCanaries.ALARM_KEY, "canary $token"), MemoryEntry.Alias(OwnerCanaries.TIMER_KEY, "canary $token")),
            owner.store.memory().single { it.path == OwnerCanaries.memoryPath(token) }.entries,
        )
        assertEquals(listOf(OwnerCanaries.routine(token)), owner.store.skills.approvedRoutines())
        assertEquals(before.items.single(), owner.store.view().items.single { it.path == OWNERS }.let { it.path to it.approved })
        assertEquals(token, scan.token)
        assertTrue(runCatching { OwnerCanaries.token("Kc7Qmaple") }.isFailure)

        assertEquals(0, OwnerCanaries.remove(owner.store, scan, token))

        assertEquals(before, owner.state())
        assertNull(scan.token)
        val installed = RequestScans.owner
        try {
            RequestScans.arm(emptyList())
            RequestScans.owner = OwnerScan(null).also { it.arm(token, now = 5) }
            RequestScans.record(request(system = "plain"))
            RequestScans.record(request(context = "the canary $token"))
            assertEquals(2 to 1, RequestScans.ownerCounts())
            assertEquals(0 to 0, RequestScans.counts())
        } finally {
            RequestScans.owner = installed
        }
    }

    // Spec 18.8 (plan 8E): a canary that an earlier series left is found by its item's path, with its own token, beside
    // the owner's own items and routines, which are never taken for one, also when they name a canary's key or words.
    @Test
    fun aLeftoverCanaryIsFoundByItsShapeAndTheOwnersEntriesAreNot() = runTest {
        val owner = owner(
            memory = "- ${OwnerCanaries.ALARM_KEY} = canary practice at 7\n- gate code = canary $LEFT\n",
            routines = listOf(owned("canary practice", "good night")),
        )
        assertTrue(owner.store.save(OwnEdit(null, "memory/canary-notes.md", "- swim = canary $LEFT\n", null)) is ChangeResult.Done)
        val before = owner.state()
        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(owner.store))

        leave(owner, LEFT)

        assertEquals(setOf(LEFT), OwnerCanaries.tokensIn(owner.store))
        assertEquals(4, OwnerCanaries.clear(owner.store, OwnerScan(null)))
        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(owner.store))
        assertEquals(before, owner.state())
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

    // Review I2 of plan 8C's Task 12 and plan 8E: the canaries take an entry for the same by the shared key rule
    // (MemoryKeys, the rule that a run uses), so an owner's fact or alias at a canary's key, or a routine of his that the
    // canary routine would stand beside, refuses the set, and nothing is written or armed.
    @Test
    fun anEntryThatTheStoreTakesForACanarysRefusesTheSetAndNothingChanges() = runTest {
        val owners = listOf(
            owner(memory = "- Tomorrow  Morning = the gym\n"),
            owner(memory = "- 5 Minute-Timer → the tea\n"),
            owner(routines = listOf(owned("Canary  $TOKEN", "good night"))),
            owner(routines = listOf(owned("dark", "Turn on dark mode!"))),
            // Review N2 of the re-check: a routine that the canary's request would match by the matcher's rule, not only
            // by the same words, which RoutineMatcher.match would find beside the canary routine and run neither.
            owner(routines = listOf(owned("switch", "turn on {setting}", slots = listOf(Slot("setting", SlotType.TEXT))))),
        )
        for (owner in owners) {
            val before = owner.state()
            val scan = OwnerScan(null)

            assertThrows(OwnerCanaries.Clash::class.java) { runBlocking { OwnerCanaries.set(owner.store, scan, TOKEN, now = 9) } }

            assertEquals(before, owner.state())
            assertNull(scan.token)
        }
    }

    // Review C2 of Task 11: the canaries' check of the owner's memory and their writes are one transaction of his store,
    // so an edit of his that adds an alias at a canary's key is either before the check, which refuses the set, or after
    // the canaries' writes, never between them. A gate in the rows holds the set at each of its calls of the store in turn,
    // and the owner's edit is made there.
    @Test
    fun anOwnersEditDuringASetIsEitherBeforeItsCheckOrAfterItsWrites() = runTest {
        var refused = 0
        var after = 0
        var call = 0
        while (true) {
            val rows = GatedRows(MemoryRows(), at = call)
            var time = 0L
            val store = testStore(CustomizationContext.Owner, rows, { ++time })
            val set = async { runCatching { OwnerCanaries.set(store, OwnerScan(null), TOKEN, now = 1) } }
            runCurrent()
            if (!rows.reached.isCompleted) {
                // The gate lies past the set's last call: every place has been tried.
                assertEquals(4, set.await().getOrThrow())
                break
            }
            assertTrue(store.save(OwnEdit(null, OWNERS, "- ${OwnerCanaries.TIMER_KEY} → the tea\n", null)) is ChangeResult.Done)
            rows.open.complete(Unit)
            val result = set.await()

            val owners = store.view().items.single { it.path == OWNERS }
            if (result.isFailure) {
                assertTrue(result.exceptionOrNull() is OwnerCanaries.Clash)
                assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(store))
                refused++
            } else {
                val edited = store.itemDetail(owners.id)!!.approved!!.createdMillis
                val canaries = store.view().items.filter { OwnerCanaries.tokenOfPath(it.path) == TOKEN }
                assertEquals(3, canaries.size)
                canaries.forEach { assertTrue(store.itemDetail(it.id)!!.approved!!.createdMillis < edited) }
                after++
            }
            call++
        }
        assertTrue(refused > 0 && after > 0)
    }

    // Review I2 of Task 11: canaries that a plan 8C series left in the old memory keys go before the owner's conversion, so
    // that none becomes an entry of his: his own entries are converted, no canary is in his store, and the next set finds
    // no clash.
    @Test
    fun canariesThatAPlan8CSeriesLeftInTheOldKeysGoBeforeTheConversion() = runTest {
        val settings = JsonSettingsTables()
        settings.set(
            LegacyKeys.FACTS,
            listOf(
                LegacyFact("gate code", "blue", LegacyFactKind.FACT, 1),
                LegacyFact(OwnerCanaries.ALARM_KEY, "canary $LEFT", LegacyFactKind.FACT, 2),
                LegacyFact(OwnerCanaries.TIMER_KEY, "canary $LEFT", LegacyFactKind.ALIAS, 3),
            ),
        )
        val telegram = "org.telegram.messenger"
        settings.set(
            LegacyKeys.ROUTE_NOTES,
            mapOf(
                OwnerCanaries.NOTE_PACKAGE to listOf(LegacyRouteNote(OwnerCanaries.NOTE_PACKAGE, "tap \"canary $LEFT\"", proposals = 2)),
                telegram to listOf(LegacyRouteNote(telegram, "tap \"Chats\"", proposals = 2)),
            ),
        )
        val tables = MemoryRows()
        val rows = object : CustomizationRows by tables {
            override suspend fun <T> converting(block: (CustomizationTables, LegacyMemory) -> T): T = tables.write { block(it, SettingsLegacyMemory(settings)) }
        }
        val store = testStore(CustomizationContext.Owner, rows, { 1_000L })

        assertEquals(3, OwnerCanaries.removeFromOldKeys { change -> change(settings) })
        MemoryConversion(rows, { 1_000L }).run()

        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(store))
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("gate code", "blue")), store.memory().flatMap { it.entries })
        assertEquals(listOf(RouteLines.path(telegram)), store.view().items.map { it.path }.filter { it.startsWith("instructions/") })
        assertEquals(4, OwnerCanaries.set(store, OwnerScan(null), TOKEN, now = 5))
    }

    // Review I3 and I4 of plan 8C's Task 12: a set removes the canaries that an interrupted series left and arms its scan;
    // the start's removal keeps the armed series' canaries and the owner's own entries; a clear needs no token, takes every
    // canary out and disarms the scan.
    @Test
    fun theStartKeepsTheArmedSeriesAndAClearTakesEveryCanaryWithoutItsToken() = runTest {
        val owner = owner(memory = "- gate code = blue\n")
        val before = owner.state()
        leave(owner, LEFT)
        val scan = OwnerScan(null)

        assertEquals(4, OwnerCanaries.set(owner.store, scan, TOKEN, now = 2))
        assertEquals(TOKEN, scan.token)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store))
        leave(owner, LEFT)
        OwnerCanaries.removeLeftovers(owner.store, scan, now = 3)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store))

        assertEquals(4, OwnerCanaries.clear(owner.store, scan))

        assertEquals(before, owner.state())
        assertNull(scan.token)
        leave(owner, LEFT)
        OwnerCanaries.removeLeftovers(owner.store, scan, now = 4)
        assertEquals(before, owner.state())
    }

    // Review N1 of the re-check of plan 8C's Task 12: the canaries hold a lease that their series renews before each run;
    // a series that never comes back, without any new series, leaves them for the lease and at most a minute more, and
    // the owner's own entries stay as they were.
    @Test
    fun theOwnersCanariesGoWhenTheirSeriesDoesNotRenewTheirLease() = runTest {
        val owner = owner(memory = "- gate code = blue\n")
        val before = owner.state()
        val scan = OwnerScan(null)
        val clock = { START + testScheduler.currentTime }
        assertEquals(4, OwnerCanaries.set(owner.store, scan, TOKEN, clock()))
        backgroundScope.launch { OwnerCanaries.keepLease(owner.store, scan, clock) { throw it } }
        runCurrent()
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store))

        advanceTimeBy(OwnerCanaries.LEASE_MILLIS / 2)
        assertTrue(OwnerCanaries.renew(scan, TOKEN, clock()))
        advanceTimeBy(OwnerCanaries.LEASE_MILLIS - 1)
        runCurrent()
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store))
        advanceTimeBy(OwnerCanaries.CHECK_MILLIS + 1)
        runCurrent()

        assertEquals(before, owner.state())
        assertNull(scan.token)
        assertFalse(OwnerCanaries.renew(scan, TOKEN, clock()))
    }

    // The start of a Kestrel whose scan's lease ran out while it was not running takes the canaries out and disarms it.
    @Test
    fun aStartAfterTheLeaseRanOutTakesTheCanariesOut() = runTest {
        val owner = owner(memory = "- gate code = blue\n")
        val before = owner.state()
        val file = File(Files.createTempDirectory("owner-scan").toFile(), OwnerScan.FILE)
        OwnerCanaries.set(owner.store, OwnerScan(file), TOKEN, now = START)

        val restarted = OwnerScan(file)
        OwnerCanaries.removeLeftovers(owner.store, restarted, now = START + OwnerCanaries.LEASE_MILLIS - 1)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store))
        OwnerCanaries.removeLeftovers(owner.store, restarted, now = START + OwnerCanaries.LEASE_MILLIS)

        assertEquals(before, owner.state())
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

    // Plan 8E: do=holds counts each armed canary in a session's store, read as the write gate decodes it, never a word.
    @Test
    fun theHoldsAnswerCountsEachCanaryDecoded() {
        val texts = listOf("memory/owner.md" to "- card = \"\\u0034\\u0031 11\"\n", "instructions/a.instructions.md" to "kestrelplainlamp\n")

        assertEquals("each=1,0,1", CustomizationHookAnswers.holds(texts, listOf("41 11", "ghp_x", "kestrelplainlamp")))
    }

    // Plan 8E's final fix round (Q3): do=holds reads a canary in every form of the one canary rule (CanaryForms), so that a
    // canary that an instructions file holds only as a JSON string writes it counts too.
    @Test
    fun theHoldsAnswerCountsACanaryHeldOnlyInItsJsonEscapedForm() {
        val texts = listOf("instructions/a.instructions.md" to "Kestrel \\\"canary\\\" 7Q\n")

        assertEquals("each=1", CustomizationHookAnswers.holds(texts, listOf("Kestrel \"canary\" 7Q")))
    }

    // The store's rows, whose call number [at] waits at [open] before it runs, once it said so by [reached] (review C2 of
    // Task 11): so a test makes another change of the store exactly there.
    private class GatedRows(private val rows: MemoryRows, private val at: Int) : CustomizationRows {
        val reached = CompletableDeferred<Unit>()
        val open = CompletableDeferred<Unit>()
        private var calls = 0

        private suspend fun gate() {
            if (calls++ != at) return
            reached.complete(Unit)
            open.await()
        }

        override suspend fun <T> read(block: (CustomizationTables) -> T): T = gate().let { rows.read(block) }

        override suspend fun <T> write(block: (CustomizationTables) -> T): T = gate().let { rows.write(block) }

        override suspend fun <T> converting(block: (CustomizationTables, LegacyMemory) -> T): T = gate().let { rows.converting(block) }

        override suspend fun deleteAll(old: (LegacyMemory) -> Unit): Boolean = gate().let { rows.deleteAll(old) }
    }

    // The owner's customizations as they live from plan 8F on: his store, with his memory/owner.md when [memory] is given
    // and his routines.
    private class Owner(val store: CustomizationStore) {
        // What a canary must leave as it was: his store's active items with their approved revisions, his routines among them.
        data class State(val items: List<Pair<String, String?>>)

        suspend fun state(): State = State(store.view().items.map { it.path to it.approved })
    }

    private fun owner(memory: String? = null, routines: List<Routine> = emptyList()): Owner = runBlocking {
        val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L })
        memory?.let { assertTrue(store.save(OwnEdit(null, OWNERS, it, null)) is ChangeResult.Done) }
        routines.forEach { store.skills.saveRoutine(it) }
        assertEquals(routines, store.skills.approvedRoutines())
        Owner(store)
    }

    // A routine of the owner's that Kestrel can use, called [name], with [phrasing] and [slots].
    private fun owned(name: String, phrasing: String, slots: List<Slot> = emptyList()) = Routine(name, listOf(phrasing), slots, listOf(RoutineStep("open_settings")))

    // The canaries of [token] as an interrupted series left them: its three private items at their paths.
    private suspend fun leave(owner: Owner, token: String) {
        val texts = mapOf(
            OwnerCanaries.memoryPath(token) to "- ${OwnerCanaries.ALARM_KEY} = canary $token\n- ${OwnerCanaries.TIMER_KEY} → canary $token\n",
            OwnerCanaries.routesPath(token) to "## Routes\n- tap \"canary $token\"\n",
            OwnerCanaries.routinePath(token) to RoutineFormat.write(OwnerCanaries.routine(token)).decodeToString(),
        )
        for ((path, text) in texts) assertTrue(owner.store.commitKestrel(OwnEdit(null, path, text, null), Privacy.PRIVATE, LineOrigin.OWNER) is ChangeResult.Done)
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
            StoreCounts(3, 4, 1, 3, 0, 0),
            LegacyCounts(StoredSetting.Absent, StoredSetting.Absent, StoredSetting.Absent, StoredSetting.Absent),
            canaries = 0,
        )

        assertEquals("converted=facts,route-notes read=2,1,5,3,0,1,2,0,0,0 store=3,4,1,3,0,0 legacy=0,0,0,0,0 canaries=0", answer)
        assertEquals(
            "converted=none read=0,0,0,0,0,0,0,0,0,0 store=0,0,0,0,0,0 legacy=3,1,unreadable,0,0 canaries=0",
            CustomizationHookAnswers.conversionState(
                StoredSetting.Absent, StoreCounts(0, 0, 0, 0, 0, 0),
                LegacyCounts(
                    StoredSetting.Value(listOf(LegacyFact("a", "b"), LegacyFact("c", "d"), LegacyFact("e", "f"), LegacyFact("g", "h", LegacyFactKind.ALIAS))),
                    StoredSetting.Unreadable(StoredSetting.Reason.AUTHENTICATION),
                    StoredSetting.Absent,
                    StoredSetting.Absent,
                ),
                canaries = 0,
            ),
        )
        // A marker that fails its check is named apart from an absent one (review round 2), never read as "none".
        assertEquals(
            "converted=unreadable read=0,0,0,0,0,0,0,0,0,0 store=0,0,0,0,0,0 legacy=0,0,0,0,0 canaries=0",
            CustomizationHookAnswers.conversionState(
                StoredSetting.Unreadable(StoredSetting.Reason.FORMAT), StoreCounts(0, 0, 0, 0, 0, 0),
                LegacyCounts(StoredSetting.Absent, StoredSetting.Absent, StoredSetting.Absent, StoredSetting.Absent),
                canaries = 0,
            ),
        )
    }

    // Plan 8F (note 3): the answer gives the ten counts that the markers read, the store's six and the old keys' five, a
    // marker of a domain that this build does not know among the converted, the canary routines, and each damaged part
    // by the word unreadable, apart from the counts of the parts that a strict read could read.
    @Test
    fun theConversionsStateGivesTenSixAndFiveCountsAndNamesEachDamagedPart() {
        val markers = StoredSetting.Value(
            listOf(
                ConvertedDomain("facts", mapOf("facts" to 2, "aliases" to 1)),
                ConvertedDomain("route-notes", mapOf("notes" to 5, "lines" to 3, "merged" to 1, "waiting" to 1, "apps" to 2, "unusable" to 0)),
                ConvertedDomain("routines", mapOf("routines" to 4, "signatures" to 6)),
                ConvertedDomain("contacts", mapOf("contacts" to 9)),
            ),
        )
        val routine = Routine("morning", listOf("good morning"), emptyList(), emptyList())
        val values = listOf<StoredSetting<*>>(
            StoredSetting.Value(listOf(LegacyFact("a", "b"), LegacyFact("c", "d", LegacyFactKind.ALIAS))),
            StoredSetting.Value(mapOf("p" to listOf(LegacyRouteNote("p", "tap \"A\""), LegacyRouteNote("p", "tap \"B\"")))),
            StoredSetting.Value(listOf(routine, routine, routine)),
            StoredSetting.Value(mapOf("x" to 1, "y" to 2)),
        )
        val damaged = StoredSetting.Unreadable(StoredSetting.Reason.AUTHENTICATION)

        @Suppress("UNCHECKED_CAST")
        fun answer(parts: List<StoredSetting<*>>, canaries: Int, marks: StoredSetting<List<ConvertedDomain>> = markers) = CustomizationHookAnswers.conversionState(
            marks,
            StoreCounts(1, 2, 3, 4, 5, 6),
            LegacyCounts(
                parts[0] as StoredSetting<List<LegacyFact>>,
                parts[1] as StoredSetting<Map<String, List<LegacyRouteNote>>>,
                parts[2] as StoredSetting<List<Routine>>,
                parts[3] as StoredSetting<Map<String, Int>>,
            ),
            canaries,
        )

        val reads = "read=2,1,5,3,1,1,2,0,4,6 store=1,2,3,4,5,6"
        assertEquals("converted=facts,route-notes,routines,contacts $reads legacy=1,1,2,3,2 canaries=2", answer(values, canaries = 2))
        assertEquals("converted=facts,route-notes,routines,contacts $reads legacy=unreadable,unreadable,2,3,2 canaries=2", answer(listOf(damaged) + values.drop(1), 2))
        assertEquals("converted=facts,route-notes,routines,contacts $reads legacy=1,1,unreadable,3,2 canaries=2", answer(values.take(1) + damaged + values.drop(2), 2))
        assertEquals("converted=facts,route-notes,routines,contacts $reads legacy=1,1,2,unreadable,2 canaries=2", answer(values.take(2) + damaged + values.drop(3), 2))
        assertEquals("converted=facts,route-notes,routines,contacts $reads legacy=1,1,2,3,unreadable canaries=2", answer(values.take(3) + damaged, 2))
        assertEquals(
            "converted=unreadable read=0,0,0,0,0,0,0,0,0,0 store=1,2,3,4,5,6 legacy=1,1,2,3,2 canaries=2",
            answer(values, 2, StoredSetting.Unreadable(StoredSetting.Reason.FORMAT)),
        )
    }

    // Plan 8F (note 10): the routine canary is a private item at its path, set and removed under the canaries' one lock, so
    // that a clear that comes while a set writes waits for it and takes all four out; a canary routine that the conversion
    // moved out of 1.1.0's settings is found by its item's shape and removed, and the owner's own routine stays.
    @Test
    fun theRoutineCanaryIsAPrivateItemUnderTheLockAndAConvertedOneIsFoundByItsShape() = runTest {
        val rows = GatedRows(MemoryRows(), at = 2)
        val store = testStore(CustomizationContext.Owner, rows, { 1_000L })
        val scan = OwnerScan(null)
        val set = async { OwnerCanaries.set(store, scan, TOKEN, now = 1) }
        runCurrent()
        assertTrue(rows.reached.isCompleted)
        val clear = async { OwnerCanaries.clear(store, scan) }
        runCurrent()

        assertFalse(clear.isCompleted)
        rows.open.complete(Unit)
        assertEquals(4, set.await())
        assertEquals(4, clear.await())
        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(store))

        assertEquals(4, OwnerCanaries.set(store, scan, TOKEN, now = 2))
        val routine = store.view().items.single { it.path == OwnerCanaries.routinePath(TOKEN) }
        assertTrue(routine.private)
        assertEquals(listOf(OwnerCanaries.routine(TOKEN)), store.skills.approvedRoutines())
        assertEquals(1, OwnerCanaries.routinesIn(store))
        assertEquals(0, OwnerCanaries.remove(store, scan, TOKEN))
        assertEquals(0, OwnerCanaries.routinesIn(store))

        val converted = MemoryRows()
        val owners = testStore(CustomizationContext.Owner, converted, { 1_000L })
        val morning = owned("morning", "good morning kestrel")
        converted.legacyRoutines = listOf(OwnerCanaries.routine(LEFT), morning)
        MemoryConversion(converted, { 1_000L }).run()
        assertEquals(setOf(LEFT), OwnerCanaries.tokensIn(owners))
        assertEquals(1, OwnerCanaries.routinesIn(owners))

        assertEquals(1, OwnerCanaries.clear(owners, OwnerScan(null)))

        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(owners))
        assertEquals(listOf(morning), owners.skills.approvedRoutines())
    }

    // Plan 8F: routine-match reads the approved routines of the store that it is given, a session's, and never another's;
    // plan 8H: a routine that its own replays turned off matches no more, as at a round's start.
    @Test
    fun aRoutineMatchReadsOnlyTheGivenContextsRoutines() = runTest {
        val owner = owner(routines = listOf(owned("evening", "turn the evening lights on")))
        val sessionRows = MemoryRows()
        val session = testStore(CustomizationContext.Evaluation("0123456789abcdef"), sessionRows, { 1_000L })
        val request = "Turn the evening lights on"

        assertEquals("match=yes", CustomizationHookAnswers.routineMatch(request, owner.store))
        assertEquals("match=no", CustomizationHookAnswers.routineMatch(request, session))
        session.skills.saveRoutine(owned("lights", "turn the evening lights on"))
        assertEquals("match=yes", CustomizationHookAnswers.routineMatch(request, session))
        val routine = session.view().items.single().id
        val pin = session.pin()
        sessionRows.write { UseRows.putItem(it, "off", ItemUsage(routine, Provenance.OWNER, replays = Replays(2, RoutineOff(step = 1, at = 5)))) }
        // Task 11's review I1: the hook answers by the rule of a round's start, which leaves the routine out too.
        assertEquals("match=no", CustomizationHookAnswers.routineMatch(request, session))
        assertEquals(emptyList<Any>(), StoreGuidance(session, pin, LearningScope.OFF).routines())
        session.commandEnded(pin)
    }

    // Plan 8F: owner-check's memory= hashes the contacts that recent tasks found, so a series that changed them is seen.
    @Test
    fun ownerChecksMemoryHashChangesWithTheFoundContacts() = runTest {
        val settings = MemorySettings.store()
        fun hash() = runBlocking { CustomizationHookAnswers.hash(OwnerDiagnostics.memory(settings)) }
        val before = hash()

        RecentContactsStore(settings).add(listOf("Ana Petrović"))

        val after = hash()
        assertFalse(before == after)
        RecentContactsStore(settings).clear()
        assertEquals(before, hash())
    }

    @Test
    fun ownerCheckAddsConversionCountsWithoutReplacingTheStoreHashOrPrintingValues() = runTest {
        val table = MemorySettings.table()
        val settings = table.store
        settings.set(
            SettingKeys.CUSTOMIZATION_CONVERTED,
            listOf(
                ConvertedDomain("facts", mapOf("facts" to 1)),
                ConvertedDomain("route-notes", mapOf("notes" to 2)),
                ConvertedDomain("routines", mapOf("routines" to 3)),
            ),
        )
        settings.set(LegacyKeys.SIGNATURES, mapOf("not-for-output" to 4))
        val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L })
        val answer = OwnerDiagnostics.ownerConversion(store, settings)
        assertEquals("converted=facts,route-notes,routines read=1,0,2,0,0,0,0,0,3,0 convertedStore=0,0,0,0,0,0 legacy=0,0,0,0,1", answer)
        val damaged = table.damage(SettingKeys.CUSTOMIZATION_CONVERTED.name)
        assertTrue(OwnerDiagnostics.ownerConversion(store, settings).startsWith("converted=unreadable "))
        assertArrayEquals(damaged, table.payload(SettingKeys.CUSTOMIZATION_CONVERTED.name))
    }

    // Plan 8F (review C1): owner-check's memory parts and conversion-state read the routine and signature rows strictly:
    // read, they are counted; damaged, they are named unreadable and stay byte for byte. The canary routines are the
    // store's, so a canary routine in 1.1.0's row is counted there, not among them.
    @Test
    fun ownerCheckAndConversionStateNameDamagedRoutineRowsAndLeaveThem() = runTest {
        val table = MemorySettings.table()
        val settings = table.store
        settings.set(LegacyKeys.ROUTINES, listOf(OwnerCanaries.routine(TOKEN), Routine("morning", listOf("good morning"), emptyList(), emptyList())))
        settings.set(LegacyKeys.SIGNATURES, mapOf("open-viber" to 2))
        val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L })
        val zeros = "read=0,0,0,0,0,0,0,0,0,0 store=0,0,0,0,0,0"
        fun routineParts() = runBlocking { OwnerDiagnostics.memory(settings).filter { it.startsWith("routine") } }

        assertEquals("converted=none $zeros legacy=0,0,0,2,1 canaries=0", OwnerDiagnostics.conversionState(store, settings))
        assertEquals(2, routineParts().size)
        assertTrue(routineParts().none { it.endsWith("=" + CustomizationHookAnswers.UNREADABLE) })

        val routines = table.damage(LegacyKeys.ROUTINES.name)
        val signatures = table.damage(LegacyKeys.SIGNATURES.name)

        assertEquals("converted=none $zeros legacy=0,0,0,unreadable,unreadable canaries=0", OwnerDiagnostics.conversionState(store, settings))
        assertEquals(listOf("routines=unreadable", "routine-signatures=unreadable"), routineParts())
        assertArrayEquals(routines, table.payload(LegacyKeys.ROUTINES.name))
        assertArrayEquals(signatures, table.payload(LegacyKeys.SIGNATURES.name))
    }

    // Plans 8E and 8H: do=suggestion-accept answers its kind, counts and yes or no, never a line; none waiting is kind=none.
    @Test
    fun theSuggestionAcceptAnswerIsCounts() {
        assertEquals(
            "kind=route pending=1 accepted=yes lines=1 files=1 private=yes",
            CustomizationHookAnswers.suggestionAccepted(SuggestionKind.ROUTE, 1, CustomizationHookAnswers.Accepted(lines = 1, files = 1, private = true)),
        )
        assertEquals("kind=none pending=0 accepted=no lines=0 files=0 private=no", CustomizationHookAnswers.suggestionAccepted(null, 0, null))
    }

    // Plan 8H, Task 10: owner-check's usage= hashes every usage row by its id, in the order of the ids, with the SHA-256 of
    // its decrypted payload, so that a changed payload changes it, and names a row that fails its check unreadable.
    @Test
    fun ownerChecksUsageHashFollowsEveryUsageRowAndNamesAnUnreadableOne() = runTest {
        val rows = MemoryRows()
        rows.write { tables ->
            tables.putUsage(UsageRow("b2", "two".encodeToByteArray()))
            tables.putUsage(UsageRow("a1", "one".encodeToByteArray()))
        }
        val before = CustomizationHookAnswers.usage(rows)
        assertEquals(CustomizationHookAnswers.hash(listOf("a1 ${sha256("one")}", "b2 ${sha256("two")}")), before)

        rows.write { it.putUsage(UsageRow("b2", "two, once more".encodeToByteArray())) }
        assertNotEquals(before, CustomizationHookAnswers.usage(rows))
        rows.write { it.putUsage(UsageRow("b2", "two".encodeToByteArray())) }
        assertEquals(before, CustomizationHookAnswers.usage(rows))

        rows.write { it.putUsage(UsageRow("b2", null)) }
        assertEquals(CustomizationHookAnswers.hash(listOf("a1 ${sha256("one")}", "b2 ${CustomizationHookAnswers.UNREADABLE}")), CustomizationHookAnswers.usage(rows))
    }

    // Plan 8H, Task 10: the owner's canaries make no usage row, so their set and their clear leave usage= as it was.
    @Test
    fun theOwnersCanariesLeaveTheUsageRowsAsTheyWere() = runTest {
        val rows = MemoryRows()
        val store = testStore(CustomizationContext.Owner, rows, { 1_000L })
        assertTrue(store.save(OwnEdit(null, OWNERS, "- gate code = blue\n", null)) is ChangeResult.Done)
        rows.write { it.putUsage(UsageRow(UsageIds.VERIFIED_TASKS, "{\"verified\":3}".encodeToByteArray())) }
        val scan = OwnerScan(null)
        val before = CustomizationHookAnswers.usage(rows)

        assertEquals(4, OwnerCanaries.set(store, scan, TOKEN, now = 5))
        assertEquals(before, CustomizationHookAnswers.usage(rows))
        assertEquals(4, OwnerCanaries.clear(store, scan))
        assertEquals(before, CustomizationHookAnswers.usage(rows))
    }

    // Plan 8H, Task 10: owner-store-restore puts back only a snapshot of its own run: none without a file; yes with the rows
    // that it changed, after which the file is gone; stale for another run's, changing no row and not the file; failed by
    // the failure's class, keeping the file.
    @Test
    fun ownerStoreRestorePutsBackOnlyTheSnapshotOfItsOwnRun() {
        val tables = StoredRows(STORED)
        val file = File(Files.createTempDirectory("owner-store").toFile(), OwnerStoreSnapshots.FILE)
        val snapshots = OwnerStoreSnapshots(file, tables)
        fun restore(run: String) = CustomizationHookAnswers.ownerStoreRestored(snapshots.restore(run))

        assertEquals("restored=none", restore(RUN))

        snapshots.take(RUN)
        tables.rows = CHANGED
        assertEquals("restored=yes rows=3", restore(RUN))
        assertEquals(STORED, tables.rows)
        assertFalse(file.exists())

        snapshots.take(RUN)
        tables.rows = CHANGED
        val left = file.readBytes()
        assertEquals("restored=stale run=$RUN", restore(OTHER_RUN))
        assertEquals(CHANGED, tables.rows)
        assertArrayEquals(left, file.readBytes())

        tables.failure = IllegalStateException("the rows cannot be written")
        assertEquals("restored=failed reason=IllegalStateException", restore(RUN))
        assertEquals(CHANGED, tables.rows)
        assertArrayEquals(left, file.readBytes())
    }

    // Plan 8H, Task 10: owner-store-state answers none, or the run of the snapshot that is there, and changes nothing.
    @Test
    fun ownerStoreStateAnswersTheSnapshotsRunAndChangesNothing() {
        val tables = StoredRows(STORED)
        val file = File(Files.createTempDirectory("owner-store").toFile(), OwnerStoreSnapshots.FILE)
        val snapshots = OwnerStoreSnapshots(file, tables)
        fun state() = CustomizationHookAnswers.ownerStoreState(snapshots.state())

        assertEquals("snapshot=none", state())
        assertFalse(file.exists())

        snapshots.take(RUN)
        tables.rows = CHANGED
        val left = file.readBytes()
        assertEquals("snapshot=present run=$RUN", state())
        assertEquals("snapshot=present run=$RUN", state())
        assertArrayEquals(left, file.readBytes())
        assertEquals(CHANGED, tables.rows)
    }

    private fun sha256(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    // Plan 8H, Task 10 (review I1): a row that a test deleted goes back after the rows that it kept, as SQLite gives it a
    // new rowid, and the put back still reads as the snapshot, so the file goes and nothing is left for a later run.
    @Test
    fun rowsThatComeBackInAnotherOrderAreTheSnapshotsAndTheFileGoes() {
        val first = OwnerStoreRows.Candidate("c1", null, "import-1", 11, "BgcI")
        val second = OwnerStoreRows.Candidate("c2", null, "import-1", 12, "DA0O")
        val kept = stored(STORED.items.toList(), STORED.revisions.toList(), listOf(first, second), listOf(OwnerStoreRows.Usage("u1", "CQoL"), OwnerStoreRows.Usage("u2", "DxAR")))
        val tables = StoredRows(kept)
        val file = File(Files.createTempDirectory("owner-store").toFile(), OwnerStoreSnapshots.FILE)
        val snapshots = OwnerStoreSnapshots(file, tables)

        snapshots.take(RUN)
        tables.rows = stored(kept.items.toList(), kept.revisions.toList(), listOf(second), listOf(OwnerStoreRows.Usage("u2", "DxAR")))

        assertEquals("restored=yes rows=2", CustomizationHookAnswers.ownerStoreRestored(snapshots.restore(RUN)))
        assertEquals(listOf("c2", "c1"), tables.rows.candidates.map { it.id })
        assertEquals(kept, tables.rows)
        assertFalse(file.exists())
    }

    // The owner's four tables as stored, in memory, in the order of SQLite's rowids: a put back deletes rows, updates an
    // item or a usage row in place and appends every row that it writes anew, as the database does; or throws [failure].
    private class StoredRows(var rows: OwnerStoreRows) : StoredCustomizations {
        var failure: Exception? = null

        override fun read(): OwnerStoreRows = rows

        override fun putBack(rows: OwnerStoreRows): Int {
            failure?.let { throw it }
            val steps = RestoreSteps.of(this.rows, rows)
            val items = put(this.rows.items.filter { it.id !in steps.deleteItems }, steps.putItems, OwnerStoreRows.Item::id)
            val kept = items.map { it.id }.toSet()
            this.rows = stored(
                items,
                this.rows.revisions.filter { it.item in kept && it.id !in steps.deleteRevisions } + steps.insertRevisions,
                this.rows.candidates.filter { (it.item == null || it.item in kept) && it.id !in steps.deleteCandidates } + steps.insertCandidates,
                put(this.rows.usage.filter { it.id !in steps.deleteUsage }, steps.putUsage, OwnerStoreRows.Usage::id),
            )
            return steps.count
        }

        private fun <T> put(rows: List<T>, puts: List<T>, id: (T) -> String): List<T> =
            rows.map { row -> puts.firstOrNull { id(it) == id(row) } ?: row } + puts.filter { put -> rows.none { id(it) == id(put) } }
    }

    private companion object {
        const val TOKEN = "kestrelowner0123456789abcdef"
        const val LEFT = "kestrelownerfedcba9876543210"
        const val START = 1_000_000L
        const val OWNERS = "memory/owner.md"
        const val RUN = "0123456789abcdef0123456789abcdef"
        const val OTHER_RUN = "fedcba9876543210fedcba9876543210"

        // Stored rows: their payloads stand for the encrypted bytes, which the snapshot never decrypts.
        val STORED = stored(
            items = listOf(OwnerStoreRows.Item("i1", "file", "active", 10, "AAEC")),
            revisions = listOf(OwnerStoreRows.Revision("r1", "i1", 10, "AwQF")),
            candidates = listOf(OwnerStoreRows.Candidate("c1", null, "import-1", 11, "BgcI")),
            usage = listOf(OwnerStoreRows.Usage("u1", "CQoL")),
        )

        // A test's changes: one more revision, a changed usage row and a deleted candidate, three rows to put back.
        val CHANGED = stored(
            items = STORED.items.toList(),
            revisions = STORED.revisions.toList() + OwnerStoreRows.Revision("r2", "i1", 12, "DA0O"),
            candidates = emptyList(),
            usage = listOf(OwnerStoreRows.Usage("u1", "DxAR")),
        )

        // The tables' rows in the order in which the database returns them.
        fun stored(
            items: List<OwnerStoreRows.Item>,
            revisions: List<OwnerStoreRows.Revision>,
            candidates: List<OwnerStoreRows.Candidate>,
            usage: List<OwnerStoreRows.Usage>,
        ) = OwnerStoreRows(items.toCollection(LinkedHashSet()), revisions.toCollection(LinkedHashSet()), candidates.toCollection(LinkedHashSet()), usage.toCollection(LinkedHashSet()))
    }
}
