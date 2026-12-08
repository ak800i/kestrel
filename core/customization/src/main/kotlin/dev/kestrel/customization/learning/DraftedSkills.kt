package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.SkillNames
import dev.kestrel.customization.store.Candidate
import dev.kestrel.customization.store.CandidateGroupSteps
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.StoreWrite
import kotlinx.serialization.json.JsonPrimitive

/**
 * A drafted skill staged for review (spec 22.8.1 and 22.6.4; plan 8H, "Changes to the design" 15): the learning loop's
 * policy of the group of candidates that a skill offer's draft becomes, on the store's primitives.
 */
internal object DraftedSkills {
    /**
     * Stages [draft], which the versatile model drafted after the owner's yes to the skill offer [offer], in [write]'s
     * transaction: the offer leaves the ledger of waiting suggestions, and the skill's `SKILL.md`, which Kestrel's code
     * builds ([DraftedSkill]), and its `routine.json` become two pending candidates of [Origin.Drafted] in one group, named
     * by the task kind's identity ([SkillOffers.fingerprint]), at the first skill folder's name under which the store holds
     * nothing (`Decoded.skillNamesInUse`). Nothing is approved: the owner reads and approves them on the Review tab.
     * [DraftStaging.Gone] when the offer no longer waits, or the draft is of another task kind.
     */
    fun stage(write: StoreWrite, draft: SkillDraft, offer: String): DraftStaging {
        val waiting = WaitingSuggestions.take(write, SkillOffers, offer)?.takeIf { it.signature == draft.signature } ?: return DraftStaging.Gone
        val slug = SkillNames.slug(draft.name, write.read.skillNamesInUse())
        val group = SkillOffers.fingerprint(waiting.signature)
        val origin = Origin.Drafted(draft.name)
        val files = listOf(Layout.skillPath(slug) to DraftedSkill.text(slug, draft), Layout.routinePath(slug) to RoutineFormat.write(draft.routine))
        files.forEachIndexed { index, (path, bytes) -> write.stage(null, path, bytes, group, origin, index) }
        return DraftStaging.Staged(group, files.size, draft.name)
    }
}

/**
 * The learning loop's steps of the candidate groups that it stages (plan 8H's whole-plan review), which every store that
 * Kestrel makes takes in its constructor: [all].
 */
object LearningGroupSteps {
    val all: List<CandidateGroupSteps> = listOf(DraftedSkillSteps)
}

/**
 * The drafted skill's group steps in the store's transactions (plan 8H, decision 15), for the groups of [Origin.Drafted]:
 * a drafted file's approval means that its task kind became a skill ([SkillOffers.made]); "Drop this draft" keeps the
 * group's identity, the task kind's, among the rejected suggestions, as Reject of its offer does, because another draft
 * would differ only by the model's words.
 */
internal object DraftedSkillSteps : CandidateGroupSteps() {
    override fun owns(origin: Origin): Boolean = origin is Origin.Drafted

    override fun approved(write: StoreWrite, candidate: Candidate) {
        candidate.importId?.let { SkillOffers.made(write, it) }
    }

    override fun dropped(write: StoreWrite, group: String, dropped: List<Candidate>) = WaitingSuggestions.reject(write, group)

    override fun toString(): String = "DraftedSkillSteps"
}

/**
 * The drafted skill's `SKILL.md` (spec 22.6.4; plan 8H, "Changes to the design" 15), which Kestrel's code builds from the
 * draft, never from the model's bytes: a front matter with `name`, its folder's name [slug], and the draft's
 * `description`, each a YAML double-quoted scalar (JSON's form of a string) that `SkillFormat` reads back to the same
 * text, then a blank line and the draft's instructions.
 */
internal object DraftedSkill {
    fun text(slug: String, draft: SkillDraft): ByteArray = buildString {
        append("---\n")
        append("name: ").append(scalar(slug)).append('\n')
        append("description: ").append(scalar(draft.description)).append('\n')
        append("---\n\n")
        if (draft.instructions.isNotEmpty()) append(draft.instructions).append('\n')
    }.encodeToByteArray()

    private fun scalar(text: String): String = JsonPrimitive(text).toString()
}
