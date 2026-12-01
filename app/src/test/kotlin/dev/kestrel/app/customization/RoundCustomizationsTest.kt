package dev.kestrel.app.customization

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.testing.FakeMemory
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Mode
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which customizations a round reads (spec 22.5.2 and 22.9.1; plan 8C), on stores in memory. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoundCustomizationsTest {
    private val ownerStore = CustomizationStore(CustomizationContext.Owner, MemoryRows(), { 1_000L })
    private val owner = CustomizationSpace(CustomizationContext.Owner, ownerStore, FakeMemory()) { RoundOverrides.NONE }
    private val session = CustomizationContext.Evaluation(SESSION)
    private val sessionStore = CustomizationStore(session, MemoryRows(), { 1_000L })
    private val sessionSpace = CustomizationSpace(session, sessionStore, FakeMemory()) { RoundOverrides("relaxed", listOf(TESTAPP)) }
    private val failures = mutableListOf<String>()

    private fun TestScope.customizations() = RoundCustomizations(owner, backgroundScope) { what, _ -> failures += what }

    private suspend fun save(store: CustomizationStore, path: String, text: String, item: String? = null, base: String? = null) =
        store.save(OwnEdit(item, path, text, base)) as ChangeResult.Done

    // Spec 22.5.2: a command's first round pins the approved revisions of the owner's store, and reads them.
    @Test
    fun aCommandsFirstRoundPinsTheOwnersApprovedRevisionsAndReadsThem() = runTest {
        val done = save(ownerStore, ALWAYS, "Answer in English.\n")

        val opened = customizations().open(pin = null, options = emptyMap()) as RoundCustomizations.Opened.Ready

        assertSame(owner, opened.space)
        assertEquals(GuidancePin(CustomizationContext.Owner, listOf(done.revision)), opened.pin)
        assertEquals(listOf(done.revision), opened.guidance.instructions().map { it.revision })
    }

    // A later round reads its pin's context and revisions: an edit since then, and an option of its input, change nothing.
    @Test
    fun aLaterRoundReadsItsPinAfterAnEditMeanwhile() = runTest {
        val customizations = customizations().apply { evaluations = EvaluationSpaces { sessionSpace } }
        val first = save(ownerStore, TRAVEL, "---\ndescription: Trips.\n---\nBook with Ana.\n")
        val pin = (customizations.open(null, emptyMap()) as RoundCustomizations.Opened.Ready).pin
        val second = save(ownerStore, TRAVEL, "---\ndescription: Trips.\n---\nBook with Mila.\n", first.item, first.revision)

        val later = customizations.open(pin, mapOf(RoundCustomizations.OPTION to SESSION)) as RoundCustomizations.Opened.Ready

        assertTrue(second.revision != first.revision)
        assertSame(owner, later.space)
        assertEquals(pin, later.pin)
        assertEquals(listOf(first.revision), later.guidance.instructions().map { it.revision })
    }

    // Spec 22.9.1: a round whose input names an open session reads that session's store, never the owner's.
    @Test
    fun aRoundWithASessionReadsThatSessionsSpace() = runTest {
        save(ownerStore, ALWAYS, "Answer in English.\n")
        val own = save(sessionStore, ALWAYS, "Answer in Serbian.\n")
        val customizations = customizations().apply { evaluations = EvaluationSpaces { id -> sessionSpace.takeIf { id == SESSION } } }

        val opened = customizations.open(null, mapOf(RoundCustomizations.OPTION to SESSION)) as RoundCustomizations.Opened.Ready

        assertSame(sessionSpace, opened.space)
        assertEquals(GuidancePin(session, listOf(own.revision)), opened.pin)
        assertEquals(listOf(own.revision), opened.guidance.instructions().map { it.revision })
    }

    // A session that is not open (a release build has none) refuses the round; it never falls back to the owner's store.
    @Test
    fun aSessionThatIsNotOpenRefusesTheRound() = runTest {
        val customizations = customizations()
        val named = mapOf(RoundCustomizations.OPTION to SESSION)

        assertEquals(RoundCustomizations.Opened.SessionEnded, customizations.open(null, named))
        customizations.evaluations = EvaluationSpaces { null }
        assertEquals(RoundCustomizations.Opened.SessionEnded, customizations.open(null, named))
        assertEquals(RoundCustomizations.Opened.SessionEnded, customizations.open(GuidancePin(session, emptyList()), emptyMap()))
        customizations.evaluations = EvaluationSpaces { sessionSpace }
        assertEquals(RoundCustomizations.Opened.SessionEnded, customizations.open(null, mapOf(RoundCustomizations.OPTION to "../owner")))
        assertTrue(customizations.open(null, named) is RoundCustomizations.Opened.Ready)
    }

    // Spec 22.9.1: Kestrel's own "remember" and "forget" write the memory of the context that their input names, and "save
    // that as" the memory of the saved goal's context; a session that is not open names none, so that such a request never
    // falls back to the owner's memory.
    @Test
    fun aRequestsMemoryIsThatOfItsInputsContext() = runTest {
        val customizations = customizations()
        val named = mapOf(RoundCustomizations.OPTION to SESSION)

        assertSame(owner.memory, customizations.memory(emptyMap()))
        assertEquals(null, customizations.memory(named))
        assertSame(owner, customizations.space(CustomizationContext.Owner))
        assertEquals(null, customizations.space(session))
        customizations.evaluations = EvaluationSpaces { id -> sessionSpace.takeIf { id == SESSION } }
        assertSame(sessionSpace.memory, customizations.memory(named))
        assertSame(sessionSpace, customizations.space(session))
        assertEquals(null, customizations.memory(mapOf(RoundCustomizations.OPTION to "../owner")))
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

    // Spec 22.9.3: a session's rounds may run in another mode and with more agent-free apps; the owner's rounds never do.
    @Test
    fun aSessionsOverridesChangeOnlyItsRoundsModeAndAgentFreeApps() {
        val settings = AgentSettings(SafetySettings(mode = Mode.STANDARD), AgentFreeApps(removed = setOf(TESTAPP, "org.example")), datamarking = true)

        val applied = RoundOverrides("full-auto", listOf(TESTAPP)).applied(settings)

        assertEquals(Mode.FULL_AUTO, applied.safety.mode)
        assertTrue(applied.agentFree.isAgentFree(TESTAPP))
        assertEquals(setOf("org.example"), applied.agentFree.removed)
        assertTrue(applied.datamarking)
        assertEquals(settings, RoundOverrides.NONE.applied(settings))
        assertEquals(listOf("standard", "relaxed", "full-auto"), Mode.entries.map(RoundOverrides::word))
        assertThrows(IllegalArgumentException::class.java) { RoundOverrides("careless") }
    }

    private companion object {
        const val SESSION = "0123456789abcdef"
        const val TESTAPP = "dev.kestrel.testapp"
        const val ALWAYS = "instructions/kestrel-instructions.md"
        const val TRAVEL = "instructions/travel.instructions.md"
    }
}
