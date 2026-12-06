package dev.kestrel.app.debug

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.AgentPorts
import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.NoGoal
import dev.kestrel.agent.goal.NoHistory
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.FakeClock
import dev.kestrel.agent.testing.FakeData
import dev.kestrel.agent.testing.FakeEyes
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.agent.testing.FakeScreen
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.CustomizationSpace
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.app.customization.RoundCustomizations
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.conversation.goal.RoundSetup
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyFactKind
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.privacy.SessionStore
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The evaluation's sessions on kestrel-api37 (main spec 22.9.1; plan 8C): a session's store, memory and file are its own,
 * and the owner's store, memory and safety settings are unchanged afterwards, by the hook's hashes. Each test closes the
 * sessions that it made; their texts are made up.
 */
@RunWith(AndroidJUnit4::class)
class EvaluationSessionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val hooks = CustomizationHooks(graph, context)
    private val made = mutableListOf<String>()

    @After
    fun cleanUp() = runBlocking {
        made.forEach { EvaluationSessions.of(graph).close(it) }
    }

    private fun ask(vararg extras: Pair<String, String>): Map<String, String> = runBlocking {
        val bundle = android.os.Bundle().apply { extras.forEach { (key, value) -> putString(key, value) } }
        hooks.run("CUSTOMIZATION_EVAL", bundle).split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    private fun pushFixture(name: String, files: Map<String, String>) {
        val folder = File(context.filesDir, CustomizationHooks.FIXTURES).apply { mkdirs() }
        ZipOutputStream(File(folder, "$name.zip").outputStream()).use { zip ->
            files.forEach { (path, text) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.encodeToByteArray())
                zip.closeEntry()
            }
        }
    }

    // Spec 22.9.1: a fixture's files are approved in the session's own store; the owner's data is unchanged afterwards.
    @Test
    fun aSessionKeepsItsFixtureInItsOwnStoreAndLeavesTheOwnersDataAsItWas() {
        val before = ask("do" to "owner-check")
        pushFixture("eval-test", mapOf("instructions/kestrel-instructions.md" to "Answer briefly.\n", "instructions/settings.instructions.md" to SETTINGS))

        val opened = ask("do" to "open", "fixture" to "eval-test", "mode" to "relaxed")
        val session = opened.getValue("session").also { made += it }

        assertEquals("2", opened["approved"])
        assertEquals("yes", ask("do" to "state", "session" to session)["open"])
        assertEquals("2", ask("do" to "state", "session" to session)["items"])
        assertTrue(session in EvaluationSessions.of(graph).sessions())
        assertFalse(File(context.filesDir, "${CustomizationHooks.FIXTURES}/eval-test.zip").exists())
        assertEquals(before, ask("do" to "owner-check"))
        assertEquals("yes", ask("do" to "close", "session" to session)["closed"])
        assertEquals("no", ask("do" to "state", "session" to session)["open"])
        assertFalse(session in SessionStore.sessions(context))
    }

    // Plan 8E: a session that an earlier build left with the old memory's keys is converted when it is opened. The session
    // is made in a registry of the test's own, whose storages go before a new registry opens the same file, as a process's
    // end and Kestrel's next start do (plan 8E's amendment "8D as built", 2).
    @Test
    fun aSessionWithTheOldKeysIsConvertedWhenItIsOpened() = runBlocking {
        val owner = EvaluationSessions.of(graph).owner
        val first = EvaluationSessions(context, owner, graph::report)
        val id = first.create(RoundOverrides.NONE)
        var holder = first
        try {
            // The old keys, as an 8C or 8D build's session holds them, written into the session's own settings, and its
            // markers as such a build left them (none).
            val settings = requireNotNull(first.settings(id))
            // Review M2 of Task 10: a new session is only marked as converted, every domain (plan 8F: the routines too), with
            // nothing read.
            val created = settings.read(SettingKeys.CUSTOMIZATION_CONVERTED)
            assertEquals(setOf("facts", "route-notes", "routines"), (created as StoredSetting.Value).value.map { it.domain }.toSet())
            settings.set(LegacyKeys.FACTS, listOf(LegacyFact("gate", "blue", LegacyFactKind.FACT, 1)))
            settings.set(SettingKeys.CUSTOMIZATION_CONVERTED, emptyList())
            assertTrue(settings.read(LegacyKeys.FACTS) is StoredSetting.Value)
            assertEquals(emptyList<MemoryEntry>(), first.open(id)!!.store.memory().flatMap { it.entries })

            // Kestrel's next start: the first registry's storages go, and a new registry opens the session's file again.
            first.release()
            val restarted = EvaluationSessions(context, owner, graph::report).also { holder = it }
            val reopened = requireNotNull(restarted.open(id))

            assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("gate", "blue")), reopened.store.memory().single().entries)
            assertEquals(StoredSetting.Absent, requireNotNull(restarted.settings(id)).read(LegacyKeys.FACTS))
        } finally {
            holder.close(id)
        }
    }

    // Review I1 of Task 10: a session whose old facts cannot be read refuses its use, while the reads that only keep its
    // storage (the sessions' folders that the owner's pick stays apart from, and its close) convert nothing: the close
    // still ends it.
    @Test
    fun aSessionWhoseOldFactsCannotBeReadRefusesItsUseAndStillCloses() = runBlocking {
        val owner = EvaluationSessions.of(graph).owner
        val first = EvaluationSessions(context, owner, graph::report)
        val id = first.create(RoundOverrides.NONE)
        var holder = first
        try {
            // The old facts' key holds a value that is no list of facts, as a damaged row is, and the markers say that no
            // domain was converted, as an 8C or 8D build left them.
            val settings = requireNotNull(first.settings(id))
            settings.set(SettingKey(LegacyKeys.FACTS.name, String.serializer(), ""), "not a list of facts")
            settings.set(SettingKeys.CUSTOMIZATION_CONVERTED, emptyList())
            assertTrue(settings.read(LegacyKeys.FACTS) is StoredSetting.Unreadable)

            first.release()
            val restarted = EvaluationSessions(context, owner, graph::report).also { holder = it }

            restarted.folderTrees()
            assertThrows(IllegalStateException::class.java) { runBlocking { restarted.open(id) } }
            assertEquals(SessionClose.Closed, restarted.close(id))
            assertFalse(id in SessionStore.sessions(context))
        } finally {
            holder.close(id)
        }
    }

    // Spec 22.9.1: a close that stopped after its mark is finished at the next start, and the session is gone at once.
    @Test
    fun aCloseThatStoppedAfterItsMarkIsFinishedAtTheNextStart() = runBlocking {
        val session = EvaluationSessions.of(graph).create(RoundOverrides.NONE).also { made += it }
        SessionStore.open(context, session).markClosing()
        val restarted = EvaluationSessions(context, EvaluationSessions.of(graph).owner, graph::report)

        assertNull(restarted.open(session))
        assertTrue(restarted.finishClosing() >= 1)

        assertFalse(session in SessionStore.sessions(context))
    }

    // Spec 22.9.1: a command that names the session reads the session's memory and store; the owner's command between two
    // of them reads the owner's, and the session's alias never reaches the owner's memory. The owner's round is refused by
    // its own preparation, so that it reads his space without pinning his store.
    @Test
    fun aSessionsCommandsReadItsSpaceAndAnOwnersCommandBetweenThemReadsTheOwners() = runBlocking {
        val before = ask("do" to "owner-check")
        val sessions = EvaluationSessions.of(graph)
        val session = sessions.create(RoundOverrides("full-auto", listOf("dev.kestrel.testapp"))).also { made += it }
        val named = mapOf(RoundCustomizations.OPTION to session)
        remember(sessions.open(session)!!, "the fixture's chat")

        val first = round(null, named)
        val owners = refusedSpace(emptyMap())
        val second = round(first.pin, emptyMap())
        try {
            assertEquals(CustomizationContext.Evaluation(session), first.pin.context)
            assertTrue(holdsKey(first.space))
            assertSame(graph.roundCustomizations.owner, owners)
            assertFalse(holdsKey(owners))
            assertEquals(first.pin, second.pin)
            assertEquals(RoundOverrides("full-auto", listOf("dev.kestrel.testapp")), second.space.overrides())
        } finally {
            first.space.store.commandEnded(first.pin)
        }
        assertEquals(before, ask("do" to "owner-check"))
    }

    // Spec 18.8 (plan 8E): the owner's canaries come and go without a trace in his hashes: their fact and alias are one
    // private memory item of his store, their route one private instructions item, and their routine (plan 8F) one private
    // routine.json, which only his context matches.
    @Test
    fun theOwnersCanariesComeAndGoAndOnlyHisMemoryMatchesHisRoutine() {
        val before = ask("do" to "owner-check")
        val session = EvaluationSessions.of(graph).let { runBlocking { it.create(RoundOverrides.NONE) } }.also { made += it }
        try {
            assertEquals("4", ask("do" to "owner-canaries", "text" to TOKEN)["present"])
            assertEquals("4", ask("do" to "owner-canaries", "text" to TOKEN)["present"])
            val items = runBlocking { graph.customizations.view().items.filter { OwnerCanaries.tokenOfPath(it.path) == TOKEN } }
            assertEquals(
                setOf(OwnerCanaries.memoryPath(TOKEN), OwnerCanaries.routesPath(TOKEN), OwnerCanaries.routinePath(TOKEN)),
                items.map { it.path }.toSet(),
            )
            assertTrue(items.all { it.private })
            assertEquals("yes", ask("do" to "routine-match", "text" to OwnerCanaries.PHRASING)["match"])
            assertEquals("no", ask("do" to "routine-match", "text" to OwnerCanaries.PHRASING, "session" to session)["match"])
        } finally {
            assertEquals("0", remove(TOKEN)["present"])
        }
        assertEquals(before, ask("do" to "owner-check"))
    }

    // Spec 18.8 (plan 8E): canaries that an interrupted series left (another token's) go when the next series sets its own,
    // so that they neither block it nor stay in the owner's store or routines.
    @Test
    fun theNextSetRemovesTheCanariesThatAnInterruptedSeriesLeft() {
        val before = ask("do" to "owner-check")
        fun tokens() = runBlocking { OwnerCanaries.tokensIn(graph.customizations) }
        try {
            assertEquals("4", ask("do" to "owner-canaries", "text" to LEFT)["present"])
            assertEquals(setOf(LEFT), tokens())

            assertEquals("4", ask("do" to "owner-canaries", "text" to TOKEN)["present"])

            assertEquals(setOf(TOKEN), tokens())
            assertEquals(TOKEN, RequestScans.owner.token)
        } finally {
            remove(LEFT)
            assertEquals("0", remove(TOKEN)["present"])
        }
        assertEquals(emptySet<String>(), tokens())
        assertEquals(before, ask("do" to "owner-check"))
    }

    // Review I4 of plan 8C's Task 12 and plan 8E: a series that was interrupted while its scan was armed left its canaries;
    // the clear takes them out of his store without their token, by their shape, disarms the scan, and leaves
    // the owner's data as it was.
    @Test
    fun aClearTakesOutTheCanariesOfAnInterruptedSeriesWithoutTheirToken() {
        val before = ask("do" to "owner-check")
        try {
            assertEquals("4", ask("do" to "owner-canaries", "text" to LEFT)["present"])
            assertEquals(LEFT, RequestScans.owner.token)

            val cleared = ask("do" to "clear-canaries")

            assertEquals("4", cleared["removed"])
            assertEquals("0", cleared["left"])
            assertNull(RequestScans.owner.token)
            assertEquals(emptySet<String>(), runBlocking { OwnerCanaries.tokensIn(graph.customizations) })
        } finally {
            remove(LEFT)
        }
        assertEquals(before, ask("do" to "owner-check"))
    }

    // Review I1 of plan 8C's Task 12: a round that still holds its session's space when the session closes fails at its
    // next use of the memory or the store, and neither the session's file nor its keys come back.
    @Test
    fun aRoundThatHoldsItsSpaceFailsAfterTheCloseAndNothingOfTheSessionComesBack() = runBlocking {
        val sessions = EvaluationSessions.of(graph)
        val session = sessions.create(RoundOverrides.NONE).also { made += it }
        val space = sessions.open(session)!!
        remember(space, "the fixture's chat")
        assertTrue(holdsKey(space))

        assertEquals(SessionClose.Closed, sessions.close(session))
        assertEquals(SessionClose.NotThere, sessions.close(session))

        assertThrows(IllegalStateException::class.java) { runBlocking { remember(space, "again") } }
        assertThrows(IllegalStateException::class.java) { runBlocking { space.store.memory() } }
        assertThrows(IllegalStateException::class.java) { runBlocking { space.routineWrites.approved() } }
        assertThrows(IllegalStateException::class.java) { runBlocking { space.store.view() } }
        assertFalse(session in SessionStore.sessions(context))
        assertTrue(KeystoreKeys.aliases(KeystoreKeys.EVALUATION_PREFIX).none { KeystoreKeys.evaluationSessionOf(it) == session })
    }

    // Review M1 and M2 of plan 8C's Task 12: a new session that its preparation does not fill, by a failure or a
    // cancellation, is closed again; a close of a session that has no file makes nothing and says so.
    @Test
    fun aSessionThatItsPreparationDoesNotFillIsClosedAndAnUnknownCloseMakesNothing() = runBlocking {
        val sessions = EvaluationSessions.of(graph)
        val failures = listOf(IllegalStateException("failed"), CancellationException("cancelled"))
        for (failure in failures) {
            var opened: String? = null
            val thrown = runCatching { sessions.withNew(RoundOverrides.NONE) { session -> opened = session; throw failure } }.exceptionOrNull()

            assertSame(failure, thrown)
            assertFalse(opened!! in SessionStore.sessions(context))
        }
        val unknown = EvaluationSessions.newId()

        assertEquals("no", ask("do" to "close", "session" to unknown)["closed"])
        assertFalse(unknown in SessionStore.sessions(context))
        assertFalse(SessionStore.fileName(unknown) in context.databaseList())
        assertTrue(KeystoreKeys.aliases(KeystoreKeys.EVALUATION_PREFIX).none { KeystoreKeys.evaluationSessionOf(it) == unknown })
    }

    // Review M3 of plan 8C's Task 12: an export takes no file's path; a share is the one action that shares one file.
    @Test
    fun anExportTakesNoItemPath() = runBlocking {
        val session = EvaluationSessions.of(graph).create(RoundOverrides.NONE).also { made += it }

        val refused = assertThrows(TestHooks.HookError::class.java) {
            ask("do" to "export", "session" to session, "itemPath" to "instructions/kestrel-instructions.md")
        }

        assertTrue(refused.message.contains("do=share"))
        assertEquals("0", ask("do" to "export", "session" to session)["files"])
    }

    private fun open(learning: Boolean, fixture: String = "none"): Map<String, String> = runBlocking {
        val bundle = android.os.Bundle().apply {
            putString("do", "open")
            putString("fixture", fixture)
            if (learning) putBoolean("learning", true)
        }
        hooks.run("CUSTOMIZATION_EVAL", bundle).split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    // Plan 8E: the hook's open with --ez learning true gives the session a space with the learning loop's full scope; one
    // without has it off (plan 8H).
    @Test
    fun theHooksOpenWithLearningGivesASpaceThatLearns() = runBlocking {
        val learning = open(learning = true).getValue("session").also { made += it }
        val plain = open(learning = false).getValue("session").also { made += it }

        assertEquals(LearningScope.FULL, EvaluationSessions.of(graph).open(learning)!!.scope())
        assertEquals(LearningScope.OFF, EvaluationSessions.of(graph).open(plain)!!.scope())
        // The owner's space learns by his own switch (spec 22.8; plan 8H), the one rule of CustomizationSpace.scope; the test
        // reads the switch and never changes it.
        val owner = if (graph.learningSwitch.on()) LearningScope.FULL else LearningScope.COUNTS
        assertEquals(owner, graph.roundCustomizations.owner.scope())
    }

    // Plan 8E: the switch is the session's own setting, so a session opened again after a restart still learns. The session
    // is made in a registry of the test's own, whose storages go before a new registry opens the same file, as a process's
    // end and Kestrel's next start do (plan 8E's amendment "8D as built", 2).
    @Test
    fun aSessionsLearningSwitchOutlivesARestart() = runBlocking {
        val owner = EvaluationSessions.of(graph).owner
        val first = EvaluationSessions(context, owner, graph::report)
        val session = first.create(RoundOverrides.NONE, learning = true)
        var holder = first
        try {
            assertEquals(LearningScope.FULL, first.open(session)!!.scope())

            first.release()
            val restarted = EvaluationSessions(context, owner, graph::report).also { holder = it }

            assertEquals(LearningScope.FULL, restarted.open(session)!!.scope())
        } finally {
            holder.close(session)
        }
    }

    // Plan 8E: a fixture that does not load closes the learning session again, as every open's does.
    @Test
    fun aFixtureThatDoesNotLoadClosesTheLearningSession() {
        val before = EvaluationSessions.of(graph).sessions().toSet()
        pushFixture("learning-broken", mapOf("notes.txt" to "Not a customization."))

        assertThrows(TestHooks.HookError::class.java) { open(learning = true, fixture = "learning-broken") }
        assertEquals(before, EvaluationSessions.of(graph).sessions().toSet())
    }

    // Plan 8H, Task 11: a session opened with its learning switch counts a verified run in its own store, recorded through
    // its round's guidance as a run's end records it, which learning-state reads by its count; the owner's store, his usage
    // rows included, stays as it was.
    @Test
    fun aLearningSessionCountsAVerifiedRunInItsOwnStoreAndLeavesTheOwnersAsItWas() = runBlocking {
        val before = ask("do" to "owner-check")
        val session = open(learning = true).getValue("session").also { made += it }
        assertEquals("0", ask("do" to "learning-state", "session" to session)["verified"])

        val round = round(null, mapOf(RoundCustomizations.OPTION to session))
        try {
            round.guidance.uses.record(RunUse(RunCourse.VERIFIED, emptyList(), emptyList(), emptyList(), emptySet(), null))
        } finally {
            round.space.store.commandEnded(round.pin)
        }

        assertEquals("1", ask("do" to "learning-state", "session" to session)["verified"])
        assertEquals(before, ask("do" to "owner-check"))
    }

    private fun remove(token: String): Map<String, String> = runBlocking {
        val bundle = android.os.Bundle().apply {
            putString("do", "owner-canaries")
            putString("text", token)
            putBoolean("remove", true)
        }
        hooks.run("CUSTOMIZATION_EVAL", bundle).split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    // The test alias at [KEY] with [value] in [space]'s store, by the memory's writer as Kestrel's own revision (plan 8E).
    private suspend fun remember(space: CustomizationSpace, value: String) {
        val writer = MemoryWriter(space.store)
        val ready = writer.check(MemoryChange.Add(EntryText.written(MemoryEntry.Alias(KEY, value)), source = MemorySource.OWNER_ASKED)) as MemoryCheck.Ready
        assertTrue(writer.apply(ready, MemoryAuthor.KESTREL) is MemoryWrite.Done)
    }

    // Whether [space]'s store holds an entry at the test alias's key.
    private suspend fun holdsKey(space: CustomizationSpace): Boolean = space.store.memory().any { file -> file.entries.any { it.key == KEY } }

    private class Round(val space: CustomizationSpace, val pin: GuidancePin, val guidance: GuidancePort)

    // A goal's round as RoundCustomizations prepares it: [pin] for a later round, null for a command's first, which pins.
    private suspend fun round(pin: GuidancePin?, options: Map<String, String>): Round {
        var prepared: CustomizationSpace? = null
        val setup = graph.roundCustomizations.goal(pin, options) { space ->
            prepared = space
            RoundCustomizations.Preparation.Pending({}) { roundPin, guidance ->
                val ports = AgentPorts(
                    FakeScreen(null), FakeEyes(), FakeData(), FakeOwner(), ScriptedModel(emptyList()), FakeApps(), space.contacts,
                    space.screenshots, FakeLog(), FakeClock(), NoGoal, NoHistory, guidance,
                )
                RoundSetup.Ready(ports, AgentSettings(datamarking = false), "task-1-0a1b2c3d", emptySet(), emptyFlow(), asksAfterReport = false, context = space.context, pin = roundPin) {}
            }
        } as RoundSetup.Ready
        return Round(prepared!!, setup.pin!!, setup.ports.guidance)
    }

    // The space that a command's round reads, by a preparation that refuses the round, so that nothing is pinned.
    private suspend fun refusedSpace(options: Map<String, String>): CustomizationSpace {
        var prepared: CustomizationSpace? = null
        graph.roundCustomizations.goal(null, options) { space ->
            prepared = space
            RoundCustomizations.Preparation.Refused(RoundSetup.Refused("refused by the test", EndReason.KESTREL_ERROR))
        }
        return prepared!!
    }

    private companion object {
        const val TOKEN = "kestrelowner0123456789abcdef"
        const val LEFT = "kestrelownerfedcba9876543210"
        const val KEY = "kestrel eval test alias 7q"
        const val SETTINGS = "---\ndescription: How to change a setting.\napplyTo: 'app:com.android.settings'\n---\nUse the search field first.\n"
    }
}
