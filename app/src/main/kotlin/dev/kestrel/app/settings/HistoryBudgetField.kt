package dev.kestrel.app.settings

import dev.kestrel.agent.loop.Conversation
import dev.kestrel.providers.profiles.HistoryBudgetChoice
import java.util.Locale

/** The context windows of a profile's two models as the agent reads them (`ModelInfos.of`); null for one not reported. */
data class ModelWindows(val lightweight: Int?, val versatile: Int?)

/**
 * The history budget on a profile's page (spec 10.6, design D54; plan 9A, Task 5B): Automatic, or the owner's number of
 * tokens from [MINIMUM] up to the larger reported window of the profile's two models less the reply, or up to
 * [NO_WINDOW_MAXIMUM] when neither reports one. The agent still caps the number per request by the model that gets it
 * (`HistoryBudget.of`), so a later change of models needs no change of the owner's number.
 */
internal object HistoryBudgetField {
    const val MINIMUM = 16_000
    const val NO_WINDOW_MAXIMUM = 1_000_000
    const val COST = "A larger history lets Kestrel remember more of a long task, but every step costs more."
    const val NO_WINDOW =
        "A chosen number applies in full only to a model that reports its window; for a model that reports none, Kestrel keeps to Automatic's budget."
    const val WINDOWS_TOO_SMALL = "These models' windows are too small for a chosen number, so Kestrel uses Automatic."

    /** Each model's window, the cost line and, when a model reports no window, where a chosen number applies. */
    fun lines(windows: ModelWindows): List<String> = listOfNotNull(
        "Lightweight model's window: ${window(windows.lightweight)}.",
        "Versatile model's window: ${window(windows.versatile)}.",
        COST,
        NO_WINDOW.takeIf { windows.lightweight == null || windows.versatile == null },
    )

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

    /** The largest number that the page accepts, or null when the models' windows leave no number from [MINIMUM] up. */
    private fun maximum(windows: ModelWindows): Int? {
        val largest = listOfNotNull(windows.lightweight, windows.versatile).maxOrNull() ?: return NO_WINDOW_MAXIMUM
        return (largest - Conversation.MAX_OUTPUT_TOKENS).takeIf { it >= MINIMUM }
    }

    private fun window(tokens: Int?): String = tokens?.let { "${grouped(it)} tokens" } ?: "unknown"

    private fun grouped(number: Int): String = String.format(Locale.ROOT, "%,d", number)
}
