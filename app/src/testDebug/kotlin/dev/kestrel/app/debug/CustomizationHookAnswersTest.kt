package dev.kestrel.app.debug

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.memory.Routine
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.agent.SettingsMemoryStore
import dev.kestrel.app.customization.JsonSettingsTables
import dev.kestrel.app.customization.LegacyKeys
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
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.LeftOut
import dev.kestrel.customization.transfer.LeftOutReason
import dev.kestrel.privacy.settings.StoredSetting
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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

    // Plan 8E: the owner's canaries are items of his store by their fixed paths, and only a canary's shape is taken for one.
    @Test
    fun theCanariesPathsHoldTheirTokenAndNothingElseIsTakenForOne() {
        val token = "kestrelowner0123456789abcdef"

        assertEquals("memory/canary-$token.md", OwnerCanaries.memoryPath(token))
        assertEquals("instructions/canary-$token.instructions.md", OwnerCanaries.routesPath(token))
        assertEquals(token, OwnerCanaries.tokenOfPath(OwnerCanaries.memoryPath(token)))
        assertEquals(token, OwnerCanaries.tokenOfPath(OwnerCanaries.routesPath(token)))
        assertEquals(null, OwnerCanaries.tokenOfPath("memory/owner.md"))
        assertEquals(null, OwnerCanaries.tokenOfPath("memory/canary-kestrelownerXYZ.md"))
    }

    // Spec 22.9.1 and 18.8 (plan 8E): the owner's canaries hold the token in each of their entries and count only
    // themselves: a set writes the fact's and alias's item and the route's item, both private, and the routine; the
    // owner's own item keeps its revision, and a remove takes exactly the canaries out again.
    @Test
    fun theOwnersCanariesCountOnlyThemselvesAndNeverReplaceHisEntries() = runTest {
        val token = OwnerCanaries.token(TOKEN)
        val owner = owner(memory = "- gate code = blue\n")
        val before = owner.state()
        val scan = OwnerScan(null)

        assertEquals(4, OwnerCanaries.set(owner.store, owner.memory, scan, token, now = 5))

        val canaries = owner.store.view().items.filter { OwnerCanaries.tokenOfPath(it.path) == token }
        assertEquals(setOf(OwnerCanaries.memoryPath(token), OwnerCanaries.routesPath(token)), canaries.map { it.path }.toSet())
        assertTrue(canaries.all { it.private })
        assertEquals(
            listOf(MemoryEntry.Fact(OwnerCanaries.ALARM_KEY, "canary $token"), MemoryEntry.Alias(OwnerCanaries.TIMER_KEY, "canary $token")),
            owner.store.memory().single { it.path == OwnerCanaries.memoryPath(token) }.entries,
        )
        assertTrue(owner.memory.entries().routines.any { it.name == OwnerCanaries.routine(token).name && it.name.contains(token) })
        assertEquals(before.items.single(), owner.store.view().items.single { it.path == OWNERS }.let { it.path to it.approved })
        assertEquals(token, scan.token)
        assertTrue(runCatching { OwnerCanaries.token("Kc7Qmaple") }.isFailure)

        assertEquals(0, OwnerCanaries.remove(owner.store, owner.memory, scan, token))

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
            routines = listOf(Routine("canary practice", listOf("good night"), emptyList(), emptyList())),
        )
        assertTrue(owner.store.save(OwnEdit(null, "memory/canary-notes.md", "- swim = canary $LEFT\n", null)) is ChangeResult.Done)
        val before = owner.state()
        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(owner.store, owner.memory))

        leave(owner, LEFT)

        assertEquals(setOf(LEFT), OwnerCanaries.tokensIn(owner.store, owner.memory))
        assertEquals(4, OwnerCanaries.clear(owner.store, owner.memory, OwnerScan(null)))
        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(owner.store, owner.memory))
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
            owner(routines = listOf(Routine("Canary  $TOKEN", listOf("good night"), emptyList(), emptyList()))),
            owner(routines = listOf(Routine("dark", listOf("Turn on dark mode!"), emptyList(), emptyList()))),
            // Review N2 of the re-check: a routine that the canary's request would match by the matcher's rule, not only
            // by the same words, which RoutineMatcher.match would find beside the canary routine and run neither.
            owner(routines = listOf(Routine("switch", listOf("good night", "turn on {setting}"), emptyList(), emptyList()))),
        )
        for (owner in owners) {
            val before = owner.state()
            val scan = OwnerScan(null)

            assertThrows(OwnerCanaries.Clash::class.java) { runBlocking { OwnerCanaries.set(owner.store, owner.memory, scan, TOKEN, now = 9) } }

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
            val store = CustomizationStore(CustomizationContext.Owner, rows, { ++time })
            val memory = SettingsMemoryStore(MemorySettings.store(), {}, { _, _ -> false }, { _, _ -> })
            val set = async { runCatching { OwnerCanaries.set(store, memory, OwnerScan(null), TOKEN, now = 1) } }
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
                assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(store, memory))
                refused++
            } else {
                val edited = store.itemDetail(owners.id)!!.approved!!.createdMillis
                val canaries = store.view().items.filter { OwnerCanaries.tokenOfPath(it.path) == TOKEN }
                assertEquals(2, canaries.size)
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
        val store = CustomizationStore(CustomizationContext.Owner, rows, { 1_000L })
        val memory = SettingsMemoryStore(MemorySettings.store(), {}, { _, _ -> false }, { _, _ -> })

        assertEquals(3, OwnerCanaries.removeFromOldKeys { change -> change(settings) })
        MemoryConversion(rows, { 1_000L }).run()

        assertEquals(emptySet<String>(), OwnerCanaries.tokensIn(store, memory))
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("gate code", "blue")), store.memory().flatMap { it.entries })
        assertEquals(listOf(RouteLines.path(telegram)), store.view().items.map { it.path }.filter { it.startsWith("instructions/") })
        assertEquals(4, OwnerCanaries.set(store, memory, OwnerScan(null), TOKEN, now = 5))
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

        assertEquals(4, OwnerCanaries.set(owner.store, owner.memory, scan, TOKEN, now = 2))
        assertEquals(TOKEN, scan.token)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store, owner.memory))
        leave(owner, LEFT)
        OwnerCanaries.removeLeftovers(owner.store, owner.memory, scan, now = 3)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store, owner.memory))

        assertEquals(4, OwnerCanaries.clear(owner.store, owner.memory, scan))

        assertEquals(before, owner.state())
        assertNull(scan.token)
        leave(owner, LEFT)
        OwnerCanaries.removeLeftovers(owner.store, owner.memory, scan, now = 4)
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
        assertEquals(4, OwnerCanaries.set(owner.store, owner.memory, scan, TOKEN, clock()))
        backgroundScope.launch { OwnerCanaries.keepLease(owner.store, owner.memory, scan, clock) { throw it } }
        runCurrent()
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store, owner.memory))

        advanceTimeBy(OwnerCanaries.LEASE_MILLIS / 2)
        assertTrue(OwnerCanaries.renew(scan, TOKEN, clock()))
        advanceTimeBy(OwnerCanaries.LEASE_MILLIS - 1)
        runCurrent()
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store, owner.memory))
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
        OwnerCanaries.set(owner.store, owner.memory, OwnerScan(file), TOKEN, now = START)

        val restarted = OwnerScan(file)
        OwnerCanaries.removeLeftovers(owner.store, owner.memory, restarted, now = START + OwnerCanaries.LEASE_MILLIS - 1)
        assertEquals(setOf(TOKEN), OwnerCanaries.tokensIn(owner.store, owner.memory))
        OwnerCanaries.removeLeftovers(owner.store, owner.memory, restarted, now = START + OwnerCanaries.LEASE_MILLIS)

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

    // The owner's memory as it lives from plan 8E on: his store, with his memory/owner.md when [memory] is given, beside
    // the SettingsMemoryStore of his routines.
    private class Owner(val store: CustomizationStore, val memory: SettingsMemoryStore) {
        // What a canary must leave as it was: his store's active items with their approved revisions, and his routines.
        data class State(val items: List<Pair<String, String?>>, val routines: List<Routine>)

        suspend fun state(): State = State(store.view().items.map { it.path to it.approved }, memory.entries().routines)
    }

    private fun owner(memory: String? = null, routines: List<Routine> = emptyList()): Owner = runBlocking {
        val store = CustomizationStore(CustomizationContext.Owner, MemoryRows(), { 1_000L })
        memory?.let { assertTrue(store.save(OwnEdit(null, OWNERS, it, null)) is ChangeResult.Done) }
        val settings = SettingsMemoryStore(MemorySettings.store(), {}, { _, _ -> false }, { _, _ -> })
        settings.changeEntries { it.copy(routines = routines) to Unit }
        Owner(store, settings)
    }

    // The canaries of [token] as an interrupted series left them: its two private items at their paths, and its routine.
    private suspend fun leave(owner: Owner, token: String) {
        val texts = mapOf(
            OwnerCanaries.memoryPath(token) to "- ${OwnerCanaries.ALARM_KEY} = canary $token\n- ${OwnerCanaries.TIMER_KEY} → canary $token\n",
            OwnerCanaries.routesPath(token) to "## Routes\n- tap \"canary $token\"\n",
        )
        for ((path, text) in texts) assertTrue(owner.store.commitKestrel(OwnEdit(null, path, text, null), Privacy.PRIVATE) is ChangeResult.Done)
        owner.memory.changeEntries { it.copy(routines = it.routines + OwnerCanaries.routine(token)) to Unit }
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

    // Plan 8E: do=suggestion-accept answers counts and yes or no, never a route.
    @Test
    fun theSuggestionAcceptAnswerIsCounts() {
        assertEquals("pending=1 accepted=yes lines=1 private=yes", CustomizationHookAnswers.suggestionAccepted(pending = 1, accepted = true, lines = 1, private = true))
    }

    private companion object {
        const val TOKEN = "kestrelowner0123456789abcdef"
        const val LEFT = "kestrelownerfedcba9876543210"
        const val START = 1_000_000L
        const val OWNERS = "memory/owner.md"
    }
}
