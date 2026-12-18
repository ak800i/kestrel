package dev.kestrel.app.settings

import dev.kestrel.agent.loop.HistoryBudget
import dev.kestrel.providers.profiles.HistoryBudgetChoice
import java.util.Locale

/** A model's context window and the most that a request may hold by the provider's list, each null when not reported. */
data class ModelWindow(val window: Int?, val promptLimit: Int? = null)

/**
 * The windows of a profile's two models as the agent reads them (`ModelInfos.of`), and whether the profile's server is a
 * local Ollama server, whose `num_ctx` holds a request and its reply.
 */
data class ModelWindows(val lightweight: ModelWindow, val versatile: ModelWindow, val localOllama: Boolean) {
    /** Each model's cap of a request by the agent's one rule ([HistoryBudget.ceiling]); null where Kestrel cannot know it. */
    internal val ceilings: Pair<Int?, Int?>
        get() = ceiling(lightweight) to ceiling(versatile)

    /** The larger of the two models' Automatic budgets ([HistoryBudget.automatic]), above which no chosen number lowers either. */
    internal val largestAutomatic: Int
        get() = maxOf(automatic(lightweight), automatic(versatile))

    private fun ceiling(model: ModelWindow): Int? = HistoryBudget.ceiling(model.window, model.promptLimit, localOllama)

    private fun automatic(model: ModelWindow): Int = HistoryBudget.automatic(model.window, model.promptLimit, localOllama)
}

/**
 * The history budget on a profile's page (spec 10.6, design D54; plan 9A, Task 5B): Automatic, or the owner's number of
 * tokens from [MINIMUM] up to the larger of the two models' Automatic budgets ([ModelWindows.largestAutomatic]), because
 * Automatic is already as much as a model accepts and a chosen number can only be lower. The agent still caps the number
 * per request by the model that gets it (`HistoryBudget.of`), so a later change of models needs no change of the owner's
 * number.
 */
internal object HistoryBudgetField {
    const val MINIMUM = 16_000
    const val COST =
        "Automatic keeps as much of a long task as the model accepts. A chosen number can only be lower: each step costs less, but Kestrel remembers less of a long task."
    val NO_WINDOW =
        "A model that reports no window keeps to Automatic's ${grouped(HistoryBudget.UNKNOWN_WINDOW_BASE)} tokens, so a larger number applies only to a model that reports its window."
    const val WINDOWS_TOO_SMALL = "These models' windows are too small for a chosen number, so Kestrel uses Automatic."

    /**
     * Each model's window, with the most that a request may hold when its provider reports that, the cost line and where
     * a chosen number applies in full: when a model has no cap, only to a model that reports its window; on a local Ollama
     * server, up to each model's cap.
     */
    fun lines(windows: ModelWindows): List<String> {
        val (lightweight, versatile) = windows.ceilings
        return listOfNotNull(
            "Lightweight model's window: ${window(windows.lightweight)}.",
            "Versatile model's window: ${window(windows.versatile)}.",
            COST,
            NO_WINDOW.takeIf { lightweight == null || versatile == null },
            if (windows.localOllama && lightweight != null && versatile != null) ollama(lightweight, versatile) else null,
        )
    }

    private fun ollama(lightweight: Int, versatile: Int): String =
        "On a local Ollama server, a chosen number applies in full only up to ${grouped(lightweight)} tokens for the lightweight model and ${grouped(versatile)} for the versatile model."

    /**
     * Saves Automatic, or the number in [text] (its commas and spaces are left out) when the page accepts it, through
     * [store]; or saves nothing and gives the sentence that says why.
     */
    suspend fun save(automatic: Boolean, text: String, windows: ModelWindows, store: suspend (HistoryBudgetChoice) -> Unit): String? =
        when (val entry = if (automatic) Entry.Accepted(HistoryBudgetChoice.Automatic) else entry(text, windows)) {
            is Entry.Accepted -> {
                store(entry.choice)
                null
            }
            is Entry.Refused -> entry.sentence
        }

    private sealed interface Entry {
        data class Accepted(val choice: HistoryBudgetChoice) : Entry

        data class Refused(val sentence: String) : Entry
    }

    private fun entry(text: String, windows: ModelWindows): Entry {
        val maximum = maximum(windows) ?: return Entry.Refused(WINDOWS_TOO_SMALL)
        val digits = text.filterNot { it == ',' || it.isWhitespace() }
        // Only digits are left, so a number too long for a Long is above any maximum.
        val number = if (digits.isNotEmpty() && digits.all { it in '0'..'9' }) digits.toLongOrNull() ?: Long.MAX_VALUE else null
        if (number == null || number < MINIMUM || number > maximum) {
            return Entry.Refused("Type a number of tokens from ${grouped(MINIMUM)} to ${grouped(maximum)}.")
        }
        return Entry.Accepted(HistoryBudgetChoice.Tokens(number.toInt()))
    }

    /** The largest number that the page accepts, or null when the models' Automatic budgets leave no number from [MINIMUM] up. */
    private fun maximum(windows: ModelWindows): Int? = windows.largestAutomatic.takeIf { it >= MINIMUM }

    // A model's window, and the most that a request may hold when its provider reports that apart from the window.
    private fun window(model: ModelWindow): String {
        val window = model.window?.let { "${grouped(it)} tokens" } ?: "unknown"
        return model.promptLimit?.let { "$window; a request may hold up to ${grouped(it)} tokens" } ?: window
    }

    private fun grouped(number: Int): String = String.format(Locale.ROOT, "%,d", number)
}
