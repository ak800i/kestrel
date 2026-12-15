package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.port.RoleModel

/**
 * The history budget of one request (spec 11.2 and D54; plan 9A, decision 1): the [tokens] that the request may hold, by
 * [RequestTokens]' count, for the model that gets it. Past it, the conversation compacts the history in stages, each down
 * to its own low-water mark in the room that the fixed part leaves ([lowWater]). The [ceiling] is the model's window less
 * the reply, and never more than the provider's prompt limit, which a request that only grows must not pass (D32 item 9),
 * or null when Kestrel knows neither. [chosen] says that the owner's number is the setting in force, not Automatic (plan
 * 9A, Task 5B), for the transcript (Task 6).
 */
class HistoryBudget internal constructor(val tokens: Int, val ceiling: Int?, private val fixed: Int, val chosen: Boolean = false) {
    /** A compaction's stages, in their order: the earlier screens shrink, then the facts, then the oldest steps go whole. */
    enum class Stage { SCREENS, FACTS, STEPS }

    /** The request's tokens at which [stage] stops: the fixed part and half the room, or three quarters for the facts. */
    fun lowWater(stage: Stage): Int {
        val room = tokens - fixed
        return fixed + if (stage == Stage.FACTS) room * 3 / 4 else room / 2
    }

    override fun toString(): String = "HistoryBudget(tokens=$tokens, ceiling=${ceiling ?: "none"}, fixed=$fixed, chosen=$chosen)"

    companion object {
        /** Automatic's budget for a model whose ceiling Kestrel does not know. */
        const val UNKNOWN_WINDOW_BASE = 32_000
        private const val OLLAMA_WINDOW = 32_768
        private const val OLLAMA_SHARE = 0.9

        /**
         * The budget of a request to [model] whose fixed part (the tools, the system prompt, the context and the task
         * message) has [fixedTokens], or null when even the floor passes the ceiling, so that the model cannot hold the task.
         * The base is [automatic]'s, or the owner's [chosen] number when it is lower (null is Automatic), because Automatic
         * is already as much as the model accepts. The floor is the fixed part, two full observations and the reply.
         */
        fun of(model: RoleModel, localOllama: Boolean, fixedTokens: Int, chosen: Int?): HistoryBudget? {
            val ceiling = ceiling(model.contextWindow, model.promptLimit, localOllama)
            val automatic = automatic(model.contextWindow, model.promptLimit, localOllama)
            val base = chosen?.let { minOf(it, automatic) } ?: automatic
            val floor = fixedTokens + 2 * ObservationBuilder.TOKEN_CAP + Conversation.MAX_OUTPUT_TOKENS
            if (ceiling != null && floor > ceiling) return null
            return HistoryBudget(minOf(maxOf(base, floor), ceiling ?: Int.MAX_VALUE), ceiling, fixedTokens, chosen = chosen != null)
        }

        /**
         * Automatic's budget before the floor (plan 9A, decision 1, as the owner amended it on 15 December: capability over
         * cost): the model's [ceiling], as much as it accepts, or [UNKNOWN_WINDOW_BASE] when Kestrel knows no ceiling. A
         * [localOllama] model always has a ceiling, its `num_ctx` rule. The profile's page takes its maximum from it, so
         * that a chosen number can only be lower.
         */
        fun automatic(window: Int?, promptLimit: Int?, localOllama: Boolean): Int =
            ceiling(window, promptLimit, localOllama) ?: UNKNOWN_WINDOW_BASE

        /**
         * The ceiling of a request to a model whose window is [window] and whose provider lets a request hold at most
         * [promptLimit] tokens, each null when not reported: the usable window less the reply, and never more than the
         * prompt limit, which the provider enforces apart from the window; or null when Kestrel knows neither.
         */
        fun ceiling(window: Int?, promptLimit: Int?, localOllama: Boolean): Int? {
            val room = usable(window, localOllama)?.let { it - Conversation.MAX_OUTPUT_TOKENS }
            return listOfNotNull(room, promptLimit).minOrNull()
        }

        // The window that a request and its reply share: for a [localOllama] model, whose `num_ctx` holds both, 90 % of the
        // window, at most [OLLAMA_WINDOW], which is also its window when unknown.
        private fun usable(window: Int?, localOllama: Boolean): Int? =
            if (localOllama) (OLLAMA_SHARE * minOf(window ?: OLLAMA_WINDOW, OLLAMA_WINDOW)).toInt() else window
    }
}
