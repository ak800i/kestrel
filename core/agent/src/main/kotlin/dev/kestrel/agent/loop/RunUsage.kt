package dev.kestrel.agent.loop

import dev.kestrel.agent.ModelUsage

/**
 * The run's one record of what each model's answers cost (spec 11.7; plan 8I's fix round): each model with its credits and
 * tokens, in the order of its first answer, which the report's usage lists and the round's credit limit sums ([Limits]),
 * so that the credits are kept once. Model IDs and numbers only.
 */
internal class RunUsage {
    private val byModel = linkedMapOf<String, ModelUsage>()

    /** Adds one answer's usage to its model's. */
    fun add(answered: ModelUsage) {
        byModel[answered.modelId] = byModel[answered.modelId]?.plus(answered) ?: answered
    }

    /** Each model's usage, in the order of its first answer. */
    val models: List<ModelUsage> get() = byModel.values.toList()

    /** The run's AI Credits, over every model. */
    val credits: Double get() = byModel.values.sumOf { it.credits }

    override fun toString(): String = "RunUsage(models=${byModel.size})"
}
