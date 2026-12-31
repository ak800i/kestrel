package dev.kestrel.app.agent

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.port.DataPort
import dev.kestrel.safety.Category

/**
 * What a debug build observes of one round of a goal for its hooks (design D28 of sub-project 5; plan 6B-basefix): the
 * texts that Kestrel says with `say` ([said]), its questions ([asked]), and the round's data tools, which [watch] may wrap. The debug source set
 * installs a witness per round through [AppGoalEnvironment.witnesses]; a release build has none, and its rounds get
 * [NONE], which observes nothing. Kestrel's final words are the conversation's (its command's outcome and record, design
 * 8.1 and 14.4 of sub-project 7), so the witness does not keep them.
 */
internal interface TaskWitness {
    fun approved(category: Category) = Unit

    fun said(text: String)

    /** Kestrel asks the owner [question], the model's or its own. */
    fun asked(question: String)

    /** The data tools that the round uses: [data] itself, or a view of it that observes their results. */
    fun watch(data: DataPort): DataPort

    /** The settings that the round runs with, its session's overrides applied (main spec 22.9.3; plan 8C). */
    fun settings(settings: AgentSettings)

    /**
     * The pin that the round reads (main spec 22.5.2), its command's, once nothing can refuse the round any more; a round
     * that Kestrel refused before it pinned anything has none (plan 8I, change 7).
     */
    fun pinned(pin: GuidancePin)

    /** What the witness observed so far. */
    val evidence: TaskEvidence

    companion object {
        /** The witness of every round of a release build: it observes nothing. */
        val NONE: TaskWitness = object : TaskWitness {
            override fun said(text: String) = Unit

            override fun asked(question: String) = Unit

            override fun watch(data: DataPort): DataPort = data

            override fun settings(settings: AgentSettings) = Unit

            override fun pinned(pin: GuidancePin) = Unit

            override val evidence: TaskEvidence get() = TaskEvidence()

            override fun toString(): String = "TaskWitness.NONE"
        }
    }
}

/**
 * What a round's witness observed: the texts that Kestrel said with `say` ([said]), its questions ([asked]), and whether a data tool's result held
 * the run's marker ([markerInData]; null when the round had no marker), and the safety mode of a round in an evaluation
 * session ([mode], by `RoundOverrides`' fixed words; null for every other round, plan 8C), and the customization context that
 * the round's pin names ([context]; null for a round that Kestrel refused before it pinned anything, plan 8I). toString
 * prints no text and no session's id.
 */
internal data class TaskEvidence(
    val said: List<String> = emptyList(),
    val markerInData: Boolean? = null,
    val mode: String? = null,
    val context: CustomizationContext? = null,
    val asked: List<String> = emptyList(),
) {
    override fun toString(): String =
        "TaskEvidence(said=${said.size} texts, asked=${asked.size}, markerInData=$markerInData, mode=$mode, context=${context?.let { it::class.simpleName }})"
}
