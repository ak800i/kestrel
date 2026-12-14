package dev.kestrel.app.customization

import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.Learning
import dev.kestrel.agent.guidance.RoutineWrites
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.memory.RoutineMaker
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.RoundModels
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What drafts a skill after the owner's yes to a skill offer on the screen (spec 22.8.1; plan 8H, "Changes to the design"
 * 15): the draft's staging, [DraftStaging.Gone] when the offer no longer waits, or null when the draft failed and the offer
 * still waits.
 */
internal fun interface SkillDrafter {
    suspend fun draft(offer: String): DraftStaging?
}

/**
 * "Draft it" on a skill offer, the transcript's card's or the Review tab's (spec 22.8.1 and 22.6.4; plan 8H, "Changes to
 * the design" 15 and 17), outside a round and off the main thread, as the offer's one flight in [drafts], which the yes by
 * voice shares (review I2): a second "Draft it" while the draft runs joins it and makes no second call, and leaving the
 * screen never cancels it. The owner's yes goes to his [learning], whose offer gives its recording and conversation; one
 * call of the versatile model of that conversation's model choice ([choiceOf], null once the conversation is gone, when
 * Auto, the owner's default profile, stands in), through the rounds' model port ([models]), drafts the skill with the
 * request's task id `skill-draft-<offer id>`; the call is written to the activity log with its credits under that task id
 * ([SkillDrafts.log]), and the profile's client counts it in the month's spending, as a round's call is; the draft is
 * staged as pending candidates for the owner's approval. It works whatever the learning switch says, because it is his
 * explicit act. A failure is reported by its class and gives null, and the offer still waits.
 */
internal class SkillDrafting(
    private val drafts: SkillDrafts,
    private val learning: Learning,
    private val routines: RoutineWrites,
    private val choiceOf: suspend (conversation: String) -> ModelChoice?,
    private val models: suspend (ModelChoice) -> ModelPort?,
    private val quoting: suspend () -> Quoting,
    private val nowMillis: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SkillDrafter {
    /** The owner's drafting: the app's drafts, his suggestions, his routines, the conversations' model choices and the rounds' models. */
    constructor(graph: AppGraph) : this(
        drafts = graph.skillDrafts,
        learning = graph.suggestions,
        routines = graph.customizations.skills.routineWrites,
        choiceOf = { id -> graph.conversationStore.get(ConversationId(id))?.model },
        models = { choice -> (graph.roundModels.choose(emptyMap(), choice, graph.roundCustomizations.owner.scriptedModel) as? RoundModels.Choice.Model)?.port },
        quoting = { Quoting(graph.settings.get(SettingKeys.ADVANCED).marking) },
        nowMillis = System::currentTimeMillis,
    )

    override suspend fun draft(offer: String): DraftStaging? = drafts.draft(offer) { withContext(io) { drafted(offer) } }

    // The offer's draft, which only its flight runs.
    private suspend fun drafted(offer: String): DraftStaging? {
        val wanted = learning.answer(offer, SuggestionAnswer.ACCEPT) as? SuggestionOutcome.DraftWanted ?: return DraftStaging.Gone
        val choice = wanted.conversation?.let { choiceOf(it) } ?: ModelChoice.Auto
        val model = models(choice) ?: return null
        val maker = RoutineMaker(model, routines, Redactor(Vault()), quoting(), RoutineMaker.logging(drafts.log(wanted.offer)), nowMillis)
        val draft = maker.draft(wanted.recording, SkillDraft.taskId(wanted.offer)) ?: return null
        return learning.stageDraft(wanted.offer, draft)
    }

    override fun toString(): String = "SkillDrafting"
}
