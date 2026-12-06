package dev.kestrel.app.customization

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.RoutineMaker
import dev.kestrel.agent.memory.RoutineStep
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
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.customization.routes.SuggestionDesk
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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
    private val store = CustomizationStore(CustomizationContext.Owner, rows, { 1_000L }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)
    private val sharesScope = CoroutineScope(Job())
    private val shares by lazy { ShareCache(temporary.newFolder(ShareCache.FOLDER), { 1_000L }, sharesScope, Dispatchers.Unconfined) }
    private val log = object : CustomizationsLog {
        override fun failure(error: Throwable) = throw error

        override fun note(note: CustomizationNote) = Unit
    }
    private val recording = Recording("Open the fixtures' button", listOf(RoutineStep(Tools.TAP, key = "open", label = "\"Open\"")), "fixtures.open.button", 900)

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
            learning = desk,
            routines = store.skills.routineWrites,
            choiceOf = { id -> pinned.takeIf { id == "c-1" } },
            models = { choice ->
                check(currentCoroutineContext()[ContinuationInterceptor] === io) { "The draft runs on its own dispatcher" }
                chosen += choice
                model
            },
            quoting = { Quoting.OFF },
            log = { taskId -> FakeLog().also { logs[taskId] = it } },
            nowMillis = { 1_000L },
            report = { _, error -> failures += error },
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
}
