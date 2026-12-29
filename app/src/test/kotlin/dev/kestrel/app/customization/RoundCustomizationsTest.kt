package dev.kestrel.app.customization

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
import dev.kestrel.agent.guidance.NoGuidance
import dev.kestrel.agent.guidance.NoLearning
import dev.kestrel.agent.guidance.NoUses
import dev.kestrel.agent.guidance.RoutineWrites
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.port.RecentContacts
import dev.kestrel.agent.port.ScreenshotConsent
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.FakeClock
import dev.kestrel.agent.testing.FakeData
import dev.kestrel.agent.testing.FakeEyes
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.agent.testing.FakeRecentContacts
import dev.kestrel.agent.testing.FakeScreen
import dev.kestrel.agent.testing.FakeScreenshotConsent
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.goal.RoundSetup
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.learning.Expiry
import dev.kestrel.customization.learning.LearningOperations
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Mode
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Which customizations a round reads, and when a round pins them (spec 22.5.2 and 22.9.1; plan 8C), on stores in memory. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoundCustomizationsTest {
    private val ownerRows = MemoryRows()
    private val ownerStore = testStore(CustomizationContext.Owner, ownerRows, { 1_000L })

    // A space of [context] over [store] whose found contacts and screenshot approvals are fakes; its rounds use [overrides],
    // and its learning switch is [learningSwitch], which is on for the owner's unless a test says otherwise.
    private fun space(
        context: CustomizationContext,
        store: CustomizationStore,
        learningSwitch: Boolean = context == CustomizationContext.Owner,
        folder: CustomizationsFolder = CustomizationsFolder.NONE,
        overrides: suspend () -> RoundOverrides = { RoundOverrides.NONE },
    ) = CustomizationSpace(context, store, FakeRecentContacts(), FakeScreenshotConsent(), folder, { learningSwitch }, overrides = overrides)

    private val owner = space(CustomizationContext.Owner, ownerStore)
    private val session = CustomizationContext.Evaluation(SESSION)
    private val sessionRows = MemoryRows()
    private val sessionStore = testStore(session, sessionRows, { 1_000L })
    private val sessionSpace = space(session, sessionStore) { RoundOverrides("relaxed", listOf(TESTAPP)) }
    private val failures = mutableListOf<String>()

    private fun TestScope.customizations() = RoundCustomizations(owner, backgroundScope) { what, _ -> failures += what }

    private suspend fun save(store: CustomizationStore, path: String, text: String, item: String? = null, base: String? = null) =
        store.save(OwnEdit(item, path, text, base)) as ChangeResult.Done

    // The store's open pins as they are stored; null before the store gave any pin.
    private suspend fun openPins(rows: MemoryRows): List<Byte>? = rows.read { it.usage(UsageIds.PINS)?.payload?.toList() }

    // The stored open pins of a store that gave a pin and ended it: none, as the store writes that.
    private suspend fun noOpenPins(): List<Byte> {
        val rows = MemoryRows()
        val store = testStore(CustomizationContext.Owner, rows, { 1_000L })
        store.commandEnded(store.pin())
        return openPins(rows)!!
    }

    // A goal round's own preparation, as AppGoalEnvironment's: it takes the space's found contacts and screenshot approvals
    // into the round's ports and
    // makes the round ready with the pin and the guidance that it is given.
    private class Round {
        var space: CustomizationSpace? = null
        var released = 0

        fun pending(space: CustomizationSpace): RoundCustomizations.Preparation {
            this.space = space
            return RoundCustomizations.Preparation.Pending({ released++ }) { pin, guidance -> ready(space.context, space.contacts, space.screenshots, pin, guidance) }
        }
    }

    // [refusal] as the round's preparation gives it, for the model or the touch watcher.
    private fun refused(refusal: RoundSetup.Refused): suspend (CustomizationSpace) -> RoundCustomizations.Preparation = { RoundCustomizations.Preparation.Refused(refusal) }

    // Spec 22.5.2: a command's first round pins the approved revisions of the owner's store once its preparation is done,
    // and reads them, with the owner's memory.
    @Test
    fun aCommandsFirstRoundPinsTheOwnersApprovedRevisionsAndReadsThem() = runTest {
        val done = save(ownerStore, ALWAYS, "Answer in English.\n")
        val round = Round()

        val ready = customizations().goal(pin = null, options = emptyMap(), round::pending) as RoundSetup.Ready

        assertSame(owner, round.space)
        assertEquals(GuidancePin(CustomizationContext.Owner, listOf(done.revision)), ready.pin)
        assertEquals(CustomizationContext.Owner, ready.context)
        assertSame(owner.contacts, ready.ports.contacts)
        assertSame(owner.screenshots, ready.ports.screenshots)
        assertEquals(listOf(done.revision), ready.ports.guidance.instructions().map { it.revision })
        assertEquals(0, round.released)
    }

    // A later round reads its pin's context and revisions: an edit since then, and an option of its input, change nothing,
    // and it pins nothing new.
    @Test
    fun aLaterRoundReadsItsPinAfterAnEditMeanwhile() = runTest {
        val customizations = customizations().apply { evaluations = EvaluationSpaces { sessionSpace } }
        val first = save(ownerStore, TRAVEL, "---\ndescription: Trips.\n---\nBook with Ana.\n")
        val pin = (customizations.goal(null, emptyMap(), Round()::pending) as RoundSetup.Ready).pin!!
        val second = save(ownerStore, TRAVEL, "---\ndescription: Trips.\n---\nBook with Mila.\n", first.item, first.revision)
        val pins = openPins(ownerRows)
        val round = Round()

        val later = customizations.goal(pin, mapOf(RoundCustomizations.OPTION to SESSION), round::pending) as RoundSetup.Ready

        assertTrue(second.revision != first.revision)
        assertSame(owner, round.space)
        assertEquals(pin, later.pin)
        assertEquals(listOf(first.revision), later.ports.guidance.instructions().map { it.revision })
        assertEquals(pins, openPins(ownerRows))
    }

    // Spec 22.9.1: a round whose input names an open session runs wholly in that session's space: its pin, its guidance and
    // its memory are the session's, never the owner's.
    @Test
    fun aRoundWithASessionRunsInThatSessionsSpace() = runTest {
        save(ownerStore, ALWAYS, "Answer in English.\n")
        val own = save(sessionStore, ALWAYS, "Answer in Serbian.\n")
        val customizations = customizations().apply { evaluations = EvaluationSpaces { id -> sessionSpace.takeIf { id == SESSION } } }
        val round = Round()

        val ready = customizations.goal(null, mapOf(RoundCustomizations.OPTION to SESSION), round::pending) as RoundSetup.Ready

        assertSame(sessionSpace, round.space)
        assertEquals(GuidancePin(session, listOf(own.revision)), ready.pin)
        assertEquals(session, ready.context)
        assertSame(sessionSpace.contacts, ready.ports.contacts)
        assertSame(sessionSpace.screenshots, ready.ports.screenshots)
        assertEquals(listOf(own.revision), ready.ports.guidance.instructions().map { it.revision })
        assertNull(openPins(ownerRows))
    }

    // Spec 22.8.3 (plan 8E's final fix round, M4; plan 8H): a space gives its rounds the learning loop's scope, by one rule:
    // the owner's full, an evaluation session's full only by its debug switch and else off; a round's guidance learns and
    // counts by its space.
    @Test
    fun aRoundLearnsByItsSpace() = runTest {
        val other = CustomizationContext.Evaluation(OTHER_SESSION)
        val learning = space(other, testStore(other, MemoryRows(), { 1_000L }), learningSwitch = true)
        val spaces = mapOf(SESSION to sessionSpace, OTHER_SESSION to learning)
        val customizations = customizations().apply { evaluations = EvaluationSpaces { spaces[it] } }

        assertEquals(listOf(LearningScope.FULL, LearningScope.OFF, LearningScope.FULL), listOf(owner, sessionSpace, learning).map { it.scope() })
        val learned = listOf(emptyMap(), mapOf(RoundCustomizations.OPTION to SESSION), mapOf(RoundCustomizations.OPTION to OTHER_SESSION)).map { options ->
            (customizations.goal(null, options, Round()::pending) as RoundSetup.Ready).ports.guidance.let { (it.learning !== NoLearning) to (it.uses !== NoUses) }
        }
        assertEquals(listOf(true to true, false to false, true to true), learned)
    }

    // Spec 22.8 (D49; plan 8H, Task 9, behaviour 1): the owner's scope is full while "Suggest memories, instructions and
    // skills" is on and only counts while it is off, read at each round's start, so that a round started after the owner
    // turned it off offers nothing and still counts; a session's scope stays by its own switch.
    @Test
    fun theOwnersScopeFollowsHisSwitchAtEachRoundsStart() = runTest {
        var on = true
        val owner = CustomizationSpace(CustomizationContext.Owner, ownerStore, FakeRecentContacts(), FakeScreenshotConsent(), CustomizationsFolder.NONE, { on }) { RoundOverrides.NONE }
        val customizations = RoundCustomizations(owner, backgroundScope) { what, _ -> failures += what }.apply { evaluations = EvaluationSpaces { sessionSpace } }
        suspend fun round(options: Map<String, String> = emptyMap()) = (customizations.goal(null, options, Round()::pending) as RoundSetup.Ready).ports.guidance
            .let { (it.learning !== NoLearning) to (it.uses !== NoUses) }

        val first = round()
        on = false
        val second = round()
        val session = round(mapOf(RoundCustomizations.OPTION to SESSION))
        on = true
        val third = round()

        assertEquals(listOf(true to true, false to true, false to false, true to true), listOf(first, second, session, third))
        assertEquals(listOf(LearningScope.FULL, LearningScope.OFF), listOf(owner.scope(), sessionSpace.scope()))
    }

    // A session that is not open (a release build has none) refuses the round before its preparation; it never falls back
    // to the owner's store.
    @Test
    fun aSessionThatIsNotOpenRefusesTheRound() = runTest {
        val customizations = customizations()
        val named = mapOf(RoundCustomizations.OPTION to SESSION)
        val round = Round()
        val ended = RoundSetup.Refused(ConversationTexts.SESSION_ENDED, EndReason.KESTREL_ERROR)

        assertEquals(ended, customizations.goal(null, named, round::pending))
        customizations.evaluations = EvaluationSpaces { null }
        assertEquals(ended, customizations.goal(null, named, round::pending))
        assertEquals(ended, customizations.goal(GuidancePin(session, emptyList()), emptyMap(), round::pending))
        customizations.evaluations = EvaluationSpaces { sessionSpace }
        assertEquals(ended, customizations.goal(null, mapOf(RoundCustomizations.OPTION to "../owner"), round::pending))
        assertNull(round.space)
        assertNull(openPins(ownerRows))
        assertTrue(customizations.goal(null, named, round::pending) is RoundSetup.Ready)
    }

    // Review I1 of plan 8C's Task 9: a first round that its preparation refuses (no model, no touch watcher), whose
    // preparation fails (a read) or that is cancelled leaves no open pin, which would push out a held goal's pin.
    @Test
    fun aFirstRoundThatIsRefusedFailsOrIsCancelledLeavesNoPin() = runTest {
        save(ownerStore, ALWAYS, "Answer in English.\n")
        val customizations = customizations()
        val noModel = RoundSetup.Refused("No profile.", EndReason.NO_PROFILE)
        val noWatcher = RoundSetup.Refused("No watcher.", EndReason.NO_SCREEN)

        assertEquals(noModel, customizations.goal(null, emptyMap(), refused(noModel)))
        assertEquals(noWatcher, customizations.goal(null, emptyMap(), refused(noWatcher)))
        assertTrue(runCatching { customizations.goal(null, emptyMap()) { throw IOException("unreadable") } }.exceptionOrNull() is IOException)
        val cancelled = launch { customizations.goal(null, emptyMap()) { awaitCancellation() } }
        runCurrent()
        cancelled.cancel()
        runCurrent()

        assertTrue(cancelled.isCancelled)
        assertNull(openPins(ownerRows))
        assertTrue(customizations.goal(null, emptyMap(), Round()::pending) is RoundSetup.Ready)
        assertTrue(openPins(ownerRows) != null)
    }

    // A first round whose pin cannot be made lets go of what its preparation started before the failure goes on.
    @Test
    fun aFirstRoundWhosePinCannotBeMadeIsReleased() = runTest {
        val failing = object : CustomizationRows by ownerRows {
            override suspend fun <T> write(block: (CustomizationTables) -> T): T = throw IOException("full")
        }
        val store = testStore(CustomizationContext.Owner, failing, { 1_000L })
        val customizations = RoundCustomizations(space(CustomizationContext.Owner, store), backgroundScope) { what, _ -> failures += what }
        val round = Round()

        val thrown = runCatching { customizations.goal(null, emptyMap(), round::pending) }.exceptionOrNull()

        assertTrue(thrown is IOException)
        assertEquals(1, round.released)
    }

    // Review m5 of the re-check of plan 8C's fix rounds: a first round whose pin was made but that cannot be made ready
    // with it ends that pin, so that the store holds no open pin of it, and lets go of what its preparation started.
    @Test
    fun aFirstRoundThatCannotBeMadeReadyWithItsPinEndsThePinAndIsReleased() = runTest {
        save(ownerStore, ALWAYS, "Answer in English.\n")
        val customizations = customizations()
        var released = 0
        var pinned: GuidancePin? = null
        val failing: suspend (CustomizationSpace) -> RoundCustomizations.Preparation = {
            RoundCustomizations.Preparation.Pending({ released++ }) { pin, _ ->
                pinned = pin
                throw IllegalStateException("the round's ports")
            }
        }

        val thrown = runCatching { customizations.goal(null, emptyMap(), failing) }.exceptionOrNull()
        runCurrent()

        assertTrue(thrown is IllegalStateException)
        assertTrue(pinned!!.revisions.isNotEmpty())
        assertEquals(1, released)
        assertEquals(noOpenPins(), openPins(ownerRows))
    }

    // Review m5: a first round that is cancelled while the store writes its pin, which that write finishes, ends the pin
    // that it made and lets go of what its preparation started.
    @Test
    fun aFirstRoundCancelledWhileItsPinIsWrittenEndsThePinAndIsReleased() = runTest {
        save(ownerStore, ALWAYS, "Answer in English.\n")
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        val gated = object : CustomizationRows by ownerRows {
            override suspend fun <T> write(block: (CustomizationTables) -> T): T {
                writes++
                gate.await()
                return ownerRows.write(block)
            }
        }
        val store = testStore(CustomizationContext.Owner, gated, { 1_000L })
        val customizations = RoundCustomizations(space(CustomizationContext.Owner, store), backgroundScope) { what, _ -> failures += what }
        val round = Round()
        var result: RoundSetup? = null
        val cancelled = launch { result = customizations.goal(null, emptyMap(), round::pending) }
        runCurrent()
        assertEquals(1, writes)

        cancelled.cancel()
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertTrue(cancelled.isCancelled)
        assertNull(result)
        assertEquals(2, writes)
        assertEquals(1, round.released)
        assertEquals(noOpenPins(), openPins(ownerRows))
        assertEquals(emptyList<String>(), failures)
    }

    // Spec 22.9.1 and 22.6.4, review M1 of plan 8C's Task 9 (plan 8F): "save that as" writes the routines of the saved
    // goal's context, a session's too, and a session that is not open refuses it; it never falls back to the owner's.
    @Test
    fun aRoutinesRoundWritesTheRoutinesOfTheSavedGoalsContext() = runTest {
        val customizations = customizations()
        var routines: RoutineWrites? = null
        val made = { space: CustomizationSpace -> routines = space.routineWrites; ready(session, FakeRecentContacts(), FakeScreenshotConsent(), null, null) }

        assertEquals(RoundSetup.Refused(ConversationTexts.SESSION_ENDED, EndReason.KESTREL_ERROR), customizations.routine(session) { made(it) })
        assertNull(routines)
        customizations.evaluations = EvaluationSpaces { id -> sessionSpace.takeIf { id == SESSION } }
        assertTrue(customizations.routine(session) { made(it) } is RoundSetup.Ready)
        requireNotNull(routines).save(routine("evening"))
        assertEquals(listOf("evening"), sessionStore.skills.approvedRoutines().map { it.name })
        assertEquals(emptyList<Routine>(), ownerStore.skills.approvedRoutines())

        routines = null
        customizations.routine(CustomizationContext.Owner) { made(it) }
        requireNotNull(routines).save(routine("morning"))
        assertEquals(listOf("morning"), ownerStore.skills.approvedRoutines().map { it.name })
        assertEquals(listOf("evening"), sessionStore.skills.approvedRoutines().map { it.name })
    }

    // Spec 22.9.1 (plan 8E): Kestrel's own "remember" and "forget" write the memory of the context that their input names;
    // a session that is not open names none, so that such a request never falls back to the owner's memory.
    @Test
    fun aRequestsMemoryWritesAreThoseOfItsInputsContext() = runTest {
        val customizations = customizations()
        val named = mapOf(RoundCustomizations.OPTION to SESSION)
        val writes = customizations.memoryWrites(emptyMap())!!

        writes.apply(writes.check(MemoryChange.Remember("gate", "blue")) as MemoryCheck.Ready, MemoryAuthor.KESTREL)

        assertEquals(1, ownerStore.memory().single().entries.size)
        assertNull(customizations.memoryWrites(named))
        assertSame(owner, customizations.space(CustomizationContext.Owner))
        assertEquals(null, customizations.space(session))
        customizations.evaluations = EvaluationSpaces { id -> sessionSpace.takeIf { id == SESSION } }
        assertSame(sessionSpace, customizations.space(session))
        assertNull(customizations.memoryWrites(mapOf(RoundCustomizations.OPTION to "../owner")))
    }

    // Spec 22.9.1 (plan 8E): Kestrel's own memory requests write the store of their input's context only.
    @Test
    fun theMemoryWritesOfASessionChangeOnlyTheSessionsStore() = runTest {
        val customizations = customizations().apply { evaluations = EvaluationSpaces { id -> sessionSpace.takeIf { id == SESSION } } }
        val writes = customizations.memoryWrites(mapOf(RoundCustomizations.OPTION to SESSION))!!
        val ready = writes.check(MemoryChange.Remember("gate", "blue")) as MemoryCheck.Ready
        writes.apply(ready, MemoryAuthor.KESTREL)

        assertEquals(1, sessionStore.memory().single().entries.size)
        assertTrue(ownerStore.memory().isEmpty())
        assertNull(customizations.memoryWrites(mapOf(RoundCustomizations.OPTION to "nosuchsession0000")))
    }

    // Spec 22.5.2: the store lets go of a revision only when its command ends, in the pin's own context.
    @Test
    fun aCommandsEndPrunesTheStoreOfItsPinsContext() = runTest {
        val first = save(ownerStore, TRAVEL, "---\ndescription: Trips.\n---\nA\n")
        val second = save(ownerStore, TRAVEL, "---\ndescription: Trips.\n---\nB\n", first.item, first.revision)
        val third = save(ownerStore, TRAVEL, "---\ndescription: Trips.\n---\nC\n", second.item, second.revision)
        val pinned = GuidancePin(CustomizationContext.Owner, listOf(first.revision))
        assertEquals(1, ownerStore.pinned(pinned).size)

        customizations().ended(pinned)
        // The end runs in the background scope, whose work advanceUntilIdle would leave; runCurrent runs it.
        runCurrent()

        assertEquals(emptyList<Any>(), ownerStore.pinned(pinned))
        val kept = GuidancePin(CustomizationContext.Owner, listOf(second.revision, third.revision))
        assertEquals(listOf(second.revision, third.revision).sortedBy { it }, ownerStore.pinned(kept).map { it.second.id }.sortedBy { it })
        assertEquals(emptyList<String>(), failures)
    }

    // Gate 8H-2: a command's end is ending from its call until its pin's release and the upkeep have run, so that the
    // device tests' guard of the owner's store waits for the store's write of the release.
    @Test
    fun aCommandsEndIsEndingUntilItsReleaseAndUpkeepHaveRun() = runTest {
        val customizations = customizations()
        val pinned = ownerStore.pin()
        assertFalse(customizations.ending)

        customizations.ended(pinned)
        assertTrue(customizations.ending)
        runCurrent()

        assertFalse(customizations.ending)
        assertEquals(noOpenPins(), openPins(ownerRows))
        assertEquals(emptyList<String>(), failures)
    }

    // Spec 22.8.2 (plan 8H, Task 5, behaviour 12): after a command's end, outside its run, each skill folder that expiry
    // marked in the pin's context is removed inside that context's folder's deletion (the owner's, or a session's own),
    // and recorded; a removal that fails is reported by its class, and the next round and the next end still run.
    @Test
    fun aCommandsEndRemovesItsContextsDueSkillFoldersInsideItsFolder() = runTest {
        val ownerFolder = RecordingFolder()
        val sessionFolder = RecordingFolder()
        val learning = CustomizationContext.Evaluation(OTHER_SESSION)
        val learningRows = MemoryRows()
        val learningStore = testStore(learning, learningRows, { 1_000L })
        val ownerSpace = space(CustomizationContext.Owner, ownerStore, folder = ownerFolder)
        val learningSpace = space(learning, learningStore, learningSwitch = true, folder = sessionFolder)
        val customizations = RoundCustomizations(ownerSpace, backgroundScope) { what, _ -> failures += what }
            .apply { evaluations = EvaluationSpaces { id -> learningSpace.takeIf { id == OTHER_SESSION } } }
        val ownerSkill = markedSkill(ownerStore, ownerRows)
        val sessionSkill = markedSkill(learningStore, learningRows)

        customizations.ended(ownerStore.pin())
        customizations.ended(learningStore.pin())
        runCurrent()

        assertEquals(listOf(ownerSkill.keys), ownerFolder.deletions)
        assertEquals(listOf(sessionSkill.keys), sessionFolder.deletions)
        for (store in listOf(ownerStore, learningStore)) {
            assertEquals(emptyList<Any>(), store.view().items)
            assertEquals(listOf("photos"), LearningOperations(store).view().removals.map { it.text })
        }

        val again = markedSkill(ownerStore, ownerRows)
        ownerFolder.failure = IOException("unreachable")
        customizations.ended(ownerStore.pin())
        runCurrent()

        assertEquals(listOf("The learning loop's upkeep"), failures)
        assertEquals(again.keys, ownerStore.view().items.map { it.id }.toSet())
        assertTrue(customizations.goal(null, emptyMap(), Round()::pending) is RoundSetup.Ready)
        ownerFolder.failure = null
        customizations.ended(ownerStore.pin())
        runCurrent()
        assertEquals(emptyList<Any>(), ownerStore.view().items)
    }

    // A skill folder "photos" in [store] that expiry marked as due, with its members at their approved revisions, as the
    // removals' stored shape holds the mark (plan 8H, Task 5); its SKILL.md is learned and due, as the usage rows' stored
    // shapes hold that, so that the removal's check of the mark's rule passes (review I1 of Task 5).
    private suspend fun markedSkill(store: CustomizationStore, rows: MemoryRows): Map<String, String?> {
        val skill = save(store, "skills/photos/SKILL.md", "---\nname: photos\ndescription: Photos.\n---\nSteps.\n")
        val shown = mapOf(skill.item to skill.revision)
        val mark = """{"removals":[],"dueFolders":[{"name":"photos","shown":{"${skill.item}":"${skill.revision}"}}]}"""
        val since = 1_000L - Expiry.AFTER_MILLIS
        val usage = """{"of":"${skill.item}","provenance":"learned","uses":0,"since":{"time":$since,"tasks":0},"strikes":0,"replays":null}"""
        rows.write {
            it.putUsage(UsageRow(UsageIds.REMOVALS, mark.encodeToByteArray()))
            it.putUsage(UsageRow("usage-${skill.item}", usage.encodeToByteArray()))
            it.putUsage(UsageRow(UsageIds.VERIFIED_TASKS, """{"verified":${Expiry.AFTER_TASKS}}""".encodeToByteArray()))
        }
        return shown
    }

    // A context's folder that records each deletion's items, and fails it with [failure] when that is set.
    private class RecordingFolder : CustomizationsFolder {
        val deletions = mutableListOf<Set<String>>()
        var failure: Exception? = null

        override suspend fun status(): FolderStatus = FolderStatus.NONE

        override suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean {
            failure?.let { throw it }
            deletions += items
            return delete(items.associateWith { setOf("folder-bytes") })
        }

        override suspend fun deletingAll(erase: suspend () -> Boolean): Boolean = erase()

        override suspend fun choose(pick: PickResult): Choice = Choice.Refused(GrantCheck.TREE)

        override fun changed() = Unit
    }

    // Spec 22.9.3: a session's rounds may run in another mode and with more agent-free apps; the owner's rounds never do.
    @Test
    fun aSessionsOverridesChangeOnlyItsRoundsModeAndAgentFreeApps() {
        val settings = AgentSettings(SafetySettings(mode = Mode.STANDARD), AgentFreeApps(removed = setOf(TESTAPP, "org.example")), datamarking = true)

        val applied = RoundOverrides("full-auto", listOf(TESTAPP)).applied(settings, CustomizationContext.Owner)

        assertEquals(Mode.FULL_AUTO, applied.safety.mode)
        assertTrue(applied.agentFree.isAgentFree(TESTAPP))
        assertEquals(setOf("org.example"), applied.agentFree.removed)
        assertTrue(applied.datamarking)
        assertEquals(settings, RoundOverrides.NONE.applied(settings, CustomizationContext.Owner))
        assertEquals(listOf("standard", "relaxed", "full-auto"), Mode.entries.map(RoundOverrides::word))
        assertThrows(IllegalArgumentException::class.java) { RoundOverrides("careless") }
    }

    private companion object {
        // A round's setup with fake ports but [contacts], [screenshots] and [guidance], as the environment would give it.
        fun ready(context: CustomizationContext, contacts: RecentContacts, screenshots: ScreenshotConsent, pin: GuidancePin?, guidance: GuidancePort?) = RoundSetup.Ready(
            AgentPorts(
                FakeScreen(null), FakeEyes(), FakeData(), FakeOwner(), ScriptedModel(emptyList()), FakeApps(), contacts, screenshots, FakeLog(), FakeClock(), NoGoal, NoHistory,
                guidance ?: NoGuidance,
            ),
            AgentSettings(datamarking = false), "task-1-0a1b2c3d", emptySet(), emptyFlow(), asksAfterReport = false, context = context, pin = pin,
        ) {}

        // A routine that Kestrel can use, called [name].
        fun routine(name: String) = Routine(name, listOf("run the $name"), emptyList(), listOf(RoutineStep("open_settings")))

        const val SESSION = "0123456789abcdef"
        const val OTHER_SESSION = "fedcba9876543210"
        const val TESTAPP = "dev.kestrel.testapp"
        const val ALWAYS = "instructions/kestrel-instructions.md"
        const val TRAVEL = "instructions/travel.instructions.md"
    }
}
