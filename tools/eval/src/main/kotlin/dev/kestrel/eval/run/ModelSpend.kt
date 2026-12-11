package dev.kestrel.eval.run

import dev.kestrel.eval.hook.HookAnswer
import kotlinx.serialization.Serializable
import java.util.Locale

/**
 * One model's part of a run or a series (spec 11.7; plan 8I's fix round, F1): the [model] that answered, as Kestrel's
 * report names it, its AI Credits and its tokens. A run that escalated to the profile's versatile model has one for each
 * model, so that its cost is explained by the model that caused it. Model IDs and numbers only.
 */
@Serializable
data class ModelSpend(
    val model: String,
    val credits: Double = 0.0,
    val input: Long = 0,
    val output: Long = 0,
    val cacheRead: Long = 0,
    val cacheWrite: Long = 0,
) {
    operator fun plus(other: ModelSpend): ModelSpend {
        require(other.model == model) { "Only one model's spending adds up." }
        return ModelSpend(model, credits + other.credits, input + other.input, output + other.output, cacheRead + other.cacheRead, cacheWrite + other.cacheWrite)
    }

    companion object {
        /** agent-task's and a run line's fields: the models in the order of their first answers, and their spending in that order. */
        const val MODELS = "models"
        const val USAGE = "usage"
        private const val NONE = "none"

        /**
         * The models of [answer] with their spending (`models=<id>,<id> usage=<credits>/<in>/<out>/<cacheRead>/<cacheWrite>,…`),
         * an empty list for `models=none`, or null when the answer names no models, as an older build's, or the two
         * fields do not match, so that a part that cannot be read is never taken for a run without a model.
         */
        fun of(answer: HookAnswer?): List<ModelSpend>? {
            val models = answer?.get(MODELS) ?: return null
            val usage = answer[USAGE] ?: return null
            if (models == NONE || usage == NONE) return emptyList<ModelSpend>().takeIf { models == usage }
            val names = models.split(',')
            val parts = usage.split(',')
            if (names.size != parts.size || names.toSet().size != names.size) return null
            return names.zip(parts).map { (name, part) ->
                val numbers = part.split('/')
                if (numbers.size != 5) return null
                val credits = numbers[0].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
                val tokens = numbers.drop(1).map { it.toLongOrNull()?.takeIf { count -> count >= 0 } ?: return null }
                ModelSpend(name, credits, tokens[0], tokens[1], tokens[2], tokens[3])
            }
        }

        /** The spending of several commands or runs, each model once, in the order of its first answer. */
        fun join(spends: List<List<ModelSpend>>): List<ModelSpend> =
            spends.flatten().fold(linkedMapOf<String, ModelSpend>()) { joined, spend ->
                joined.also { it[spend.model] = it[spend.model]?.plus(spend) ?: spend }
            }.values.toList()

        /** [spends] as agent-task answers them: `models=… usage=…`, with `none` for a run that no model answered. */
        fun fields(spends: List<ModelSpend>): String {
            val models = spends.joinToString(",") { it.model }.ifEmpty { NONE }
            val usage = spends.joinToString(",") { "${format(it.credits)}/${it.input}/${it.output}/${it.cacheRead}/${it.cacheWrite}" }.ifEmpty { NONE }
            return "$MODELS=$models $USAGE=$usage"
        }

        /**
         * The AI Credits of a run by its [answer] (plan 8I's fix round, F1): the sum over the models that it names, else its
         * `credits=`, else null; the one reading of a run's credits, so that the series' credits are the sum over all models.
         */
        fun credits(answer: HookAnswer?): String? = of(answer)?.let { spends -> format(spends.sumOf { it.credits }) } ?: answer?.get("credits")

        private fun format(credits: Double): String = String.format(Locale.ROOT, "%.2f", credits)
    }
}
