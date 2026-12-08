package dev.kestrel.app.customization

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.memory.OfferDraftState
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.RoutineMaker
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.tools.Tools
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.customization.screen.CustomizationNote
import dev.kestrel.app.customization.screen.CustomizationsLog
import dev.kestrel.app.customization.screen.CustomizationsModel
import dev.kestrel.app.customization.screen.CustomizationsTab
import dev.kestrel.app.customization.screen.OfferDraft
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.ContinuationInterceptor

/** "Draft it" on a skill offer (spec 22.8.1; plan 8H, Task 8, behaviour 16), on a store in memory with a scripted model. */
class SkillDraftingTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val rows = MemoryRows()
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { 1_000L }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)
    private val sharesScope = CoroutineScope(Job())
    private val shares by lazy { ShareCache(temporary.newFolder(ShareCache.FOLDER), { 1_000L }, sharesScope, Dispatchers.Unconfined) }
    private val log = object : CustomizationsLog {
        override fun failure(error: Throwable) = throw error

        override fun note(note: CustomizationNote) = Unit
    }
    private val recording = Recording("Open the fixtures' button", listOf(RoutineStep(Tools.TAP, key = "open", label = "\"Open\"")), "fixtures.open.button")

    private val draftReply = ScriptedModel.json(
        mapOf(
            "tool" to RoutineMaker.DRAFT_TOOL_NAME,
            "arguments" to mapOf(
                "slots" to emptyList<Any>(),
                "uses" to emptyList<Any>(),
                "phrasings" to listOf("open the fixtures button", "press open in fixtures", "tap the fixtures open button"),
                "name" to "Fixtures open",
                "description" to "Opens the fixtures' button.",
                "instructions" to "Tap Open in Kestrel fixtures.",
            ),
        ),
    ).jsonObject

    @After
    fun cancelShares() = sharesScope.cancel()

    // Behaviour 16: "Draft it" drafts off the main thread with the model of the offer's conversation's choice (Auto, the
    // owner's default profile, once that conversation is gone), under the task id skill-draft-<offer id>, logs the call
    // with its credits, and the Review tab shows the draft's group; a draft that fails says so and leaves the offer. The
    // learning switch is not read: drafting is the owner's own act (plan 8H, "Changes to the design" 17).
    @Test
    fun draftItDraftsWithTheOffersModelOffTheMainThreadAndTheReviewTabShowsTheDraft() = runTest {
        val io = StandardTestDispatcher(testScheduler, "io")
        val pinned = ModelChoice.Pinned("profile-1", "model-1")
        var model = ScriptedModel(listOf(draftReply))
        val chosen = mutableListOf<ModelChoice>()
        val logs = mutableMapOf<String, FakeLog>()
        val failures = mutableListOf<Throwable>()
        val drafting = SkillDrafting(
            drafts = SkillDrafts(backgroundScope, { taskId -> FakeLog().also { logs[taskId] = it } }, {}) { _, error -> failures += error },
            learning = desk,
            routines = store.skills.routineWrites,
            choiceOf = { id -> pinned.takeIf { id == "c-1" } },
            models = { choice ->
                check(currentCoroutineContext()[ContinuationInterceptor] === io) { "The draft runs on its own dispatcher" }
                chosen += choice
                model
            },
            quoting = { Quoting.OFF },
            nowMillis = { 1_000L },
            io = io,
        )
        val screen = CustomizationsModel(store, desk, drafting, LearningSwitch(MemorySettings.store()), shares, log, CustomizationsFolder.NONE, ComposerHandoff())
        val offer = desk.offerSkill("fixtures.open.button", recording, "c-1")!!

        screen.learning.draft(offer.id)

        assertEquals(listOf<ModelChoice>(pinned), chosen)
        assertEquals("skill-draft-${offer.id}", model.requests.single().meta.taskId)
        assertTrue(logs.getValue("skill-draft-${offer.id}").texts(TaskLog.Kind.REPLY).single().contains("credits="))
        val state = screen.state.value
        assertEquals(CustomizationsTab.REVIEW, state.tab)
        assertEquals(listOf("Drafted skill Fixtures open, 2 files"), state.groups.map { it.title })
        assertNull(state.message)
        assertTrue(state.suggestions.isEmpty())
        assertTrue(failures.isEmpty())

        model = ScriptedModel(listOf(buildJsonObject { put("error", "ServerError") }))
        val second = desk.offerSkill("fixtures.close.button", recording.copy(signature = "fixtures.close.button"), "gone")!!

        screen.learning.draft(second.id)

        assertEquals(ModelChoice.Auto, chosen.last())
        assertEquals(ConversationTexts.SKILL_NOT_DRAFTED, screen.state.value.message)
        assertEquals(listOf(second.id), desk.pending().map { it.id })
        assertTrue(logs.getValue("skill-draft-${second.id}").texts(TaskLog.Kind.ERROR).single().startsWith("draft_skill"))
    }

    // Review I2: the drafting of this test's store, whose model answers [replies] in order once [gate] lets it, counting
    // its calls in [calls] and its staged drafts in [staged]; its flights run in [scope], the app's, and its failures go to
    // [failures].
    private class Drafting(scope: CoroutineScope, desk: SuggestionDesk, store: CustomizationStore, replies: List<JsonObject>) {
        val gate = CompletableDeferred<Unit>()
        val model = ScriptedModel(replies)
        var calls = 0
        var staged = 0
        val failures = mutableListOf<Throwable>()
        val drafts = SkillDrafts(scope, { FakeLog() }, { staged++ }) { _, error -> failures += error }
        val drafting = SkillDrafting(
            drafts = drafts,
            learning = desk,
            routines = store.skills.routineWrites,
            choiceOf = { null },
            models = {
                calls++
                gate.await()
                model
            },
            quoting = { Quoting.OFF },
            nowMillis = { 1_000L },
            io = Dispatchers.Unconfined,
        )
    }

    // Review I2: two "Draft it" for one offer while its draft runs make one model call, and both see the staged draft.
    @Test
    fun twoDraftItForOneOfferMakeOneCallAndBothSeeTheDraft() = runTest {
        val drafting = Drafting(this, desk, store, listOf(draftReply))
        val offer = desk.offerSkill("fixtures.open.button", recording, null)!!

        val first = async { drafting.drafting.draft(offer.id) }
        val second = async { drafting.drafting.draft(offer.id) }
        runCurrent()
        assertEquals(OfferDraftState.Drafting, drafting.drafts.states.value[offer.id])
        drafting.gate.complete(Unit)

        val staged = first.await() as DraftStaging.Staged
        assertEquals(staged, second.await())
        assertEquals("Fixtures open", staged.name)
        assertEquals(1, drafting.calls)
        assertEquals(1, drafting.model.requests.size)
        assertEquals(OfferDraftState.Ended(staged), drafting.drafts.states.value[offer.id])
    }

    // Review I2: leaving the screen cancels the caller's scope, not the draft, which is staged, and the next screen reads how
    // it ended.
    @Test
    fun leavingTheScreenNeverCancelsTheDraft() = runTest {
        val drafting = Drafting(this, desk, store, listOf(draftReply))
        val offer = desk.offerSkill("fixtures.open.button", recording, null)!!
        val screen = CoroutineScope(coroutineContext + Job())

        screen.launch { drafting.drafting.draft(offer.id) }
        runCurrent()
        screen.cancel()
        drafting.gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, drafting.model.requests.size)
        assertTrue(desk.pending().isEmpty())
        assertEquals(listOf("skills/fixtures-open/SKILL.md", "skills/fixtures-open/routine.json"), store.view().pending.map { it.path })
        assertEquals(mapOf(offer.id to OfferDraft.WAITS), OfferDraft.of(drafting.drafts.states.value))
        // Task 9's review, M1: the staged draft counts among the changes to review at once, also with its screen left.
        assertEquals(1, drafting.staged)
    }

    // Review I2: a draft that failed lets go of its offer, so that a new yes drafts it again.
    @Test
    fun aFailedDraftLetsANewYesDraftAgain() = runTest {
        val drafting = Drafting(this, desk, store, listOf(buildJsonObject { put("error", "ServerError") }, draftReply))
        drafting.gate.complete(Unit)
        val offer = desk.offerSkill("fixtures.open.button", recording, null)!!

        assertNull(drafting.drafting.draft(offer.id))
        assertEquals(mapOf(offer.id to OfferDraft.FAILED), OfferDraft.of(drafting.drafts.states.value))
        assertEquals(0, drafting.staged)
        assertEquals(listOf(offer.id), desk.pending().map { it.id })

        assertTrue(drafting.drafting.draft(offer.id) is DraftStaging.Staged)
        assertEquals(2, drafting.calls)
        assertTrue(desk.pending().isEmpty())
    }
}
