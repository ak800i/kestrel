package dev.kestrel.eval.run

import java.util.Locale

/**
 * A live series' budget of AI Credits (`--credit-budget`; plan 8I, Task 4, I8): it counts the series' own run lines, the
 * re-runs of `suite --compare` of the same call too, each by its `credits=`, a line whose credits are `unknown` as 1.0,
 * and lets the next run start only while it has spent less than its [limit]. So a series passes its budget by at most the
 * cost of the run that was under way. Both threads of a stop may add a line.
 */
class CreditBudget(val limit: Double) {
    init {
        require(limit.isFinite() && limit > 0) { "A credit budget is a positive number of AI Credits." }
    }

    /** The AI Credits that the counted lines spent. */
    @Volatile
    var spent: Double = 0.0
        private set

    @Synchronized
    fun add(line: RunLine) {
        spent += cost(line)
    }

    /** Whether the next run may start: false once [spent] reached [limit]. */
    fun allowsNext(): Boolean = spent < limit

    /** The AI Credits left before [limit], never below 0. */
    fun remaining(): Double = maxOf(0.0, limit - spent)

    override fun toString(): String = "CreditBudget(limit=${format(limit)}, spent=${format(spent)})"

    companion object {
        /** What a credit that cannot be read counts as: a live run's typical cost, so that the budget never misses it. */
        const val UNKNOWN = 1.0

        /** [line]'s AI Credits: its `credits=`, and [UNKNOWN] for `unknown` or anything else that is no number. */
        fun cost(line: RunLine): Double = known(line) ?: UNKNOWN

        /** [line]'s AI Credits when its `credits=` is a number that they can be, else null: the one reading of a line's credits. */
        fun known(line: RunLine): Double? = line.spentCredits.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }

        /** AI Credits as the tool prints them, with two decimals. */
        fun format(credits: Double): String = String.format(Locale.ROOT, "%.2f", credits)
    }
}

/**
 * A series stopped starting runs because its [budget] was spent (plan 8I, Task 4); the tool ends with exit code 7. The
 * task under way has `reason=stopped` lines for its runs left, the later tasks have none, and `--resume` runs both.
 */
class BudgetReached(val budget: CreditBudget) :
    Exception("credit budget ${CreditBudget.format(budget.limit)} reached (${CreditBudget.format(budget.spent)} spent)")

/**
 * What a series tells its runner (plan 8I, Task 4): whether its next run may start, by its credit budget, and the AI
 * Credits that its runs spent so far, which the progress lines show; null without a budget.
 */
interface SeriesGate {
    fun allowsRun(): Boolean

    val spent: Double?

    companion object {
        /** A runner without a series' budget: every run may start. */
        val OPEN: SeriesGate = object : SeriesGate {
            override fun allowsRun(): Boolean = true

            override val spent: Double? = null

            override fun toString(): String = "SeriesGate.OPEN"
        }
    }
}
