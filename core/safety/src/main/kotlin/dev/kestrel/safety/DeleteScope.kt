package dev.kestrel.safety

import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowSummary

/**
 * What a delete removes, as the safety check reads it from the element that the press lands on and its window (spec 12.4;
 * plan 9B, A79): the rows that the window shows as selected, else the one row of a list that holds the pressed control,
 * else the item that the window shows, which its title may name, or what Kestrel cannot tell. A delete's question names
 * this scope, and a loop over a list's rows may only delete one row at a time.
 */
sealed interface DeleteScope {
    /** The [count] rows that the window shows checked, a selection. */
    data class Selection(val count: Int) : DeleteScope

    /** The one row of a list that holds the pressed control: the row's element at [row]. */
    data class Row(val row: Int) : DeleteScope

    /** The item that the window shows, or what Kestrel cannot tell. */
    data object Screen : DeleteScope

    companion object {
        /** The scope of a delete that lands on element [pressed] of [screen], in [window]. */
        fun of(screen: ScreenSnapshot, pressed: Int?, window: WindowSummary?): DeleteScope {
            // Only the selected rows of a list count, never a checked switch beside it (review 2 M8).
            val selected = window?.let { ContextRules.checkedRows(screen, it.id).size } ?: 0
            if (selected > 0) return Selection(selected)
            // A control inside a row of a list deletes that row (plan 9B, fix round 2).
            return pressed?.let { ContextRules.row(screen, it) }?.takeIf { it != pressed }?.let(::Row) ?: Screen
        }
    }
}
