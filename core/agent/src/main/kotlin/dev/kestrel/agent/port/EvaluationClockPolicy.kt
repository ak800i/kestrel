package dev.kestrel.agent.port

import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.ActionKind
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

data class AlarmIdentity(
    val label: String?,
    val time: LocalTime,
    val days: Set<DayOfWeek>,
    val firstRing: LocalDate,
    val finalDate: LocalDate?,
) {
    override fun toString() = "AlarmIdentity(days=${days.size})"
}

enum class OperationState { LAUNCHING, LAUNCHED, MOVING, SAVED, DONE }
enum class ClockControl { CARD, EDIT_DATE, MONTH, DAY, CONFIRM, SAVE, DISCARD }

interface EvaluationClockPolicy {
    /**
     * Whether a proposal of [tool] and [kind] may run while [front] is the clock app [clock]: one that acts on no screen,
     * such as a read of data, a question or an intent of the data tools, whose clock intents [dispatch] decides, always;
     * on the clock's screen, only the moves that change nothing there.
     */
    fun allowsScreenAction(tool: String, kind: ActionKind, front: String?, clock: String?): Boolean =
        front != clock || kind in OFF_SCREEN || tool in SAFE
    suspend fun authorize(plan: AlarmIdentity, now: LocalDateTime): String?
    suspend fun activeRun(): String?
    suspend fun dispatch(run: String, operation: String?, intent: IntentSpec, send: suspend () -> ActionOutcome): ActionOutcome?
    suspend fun advance(id: String, state: OperationState): Boolean
    suspend fun moving(id: String): Boolean
    fun observed(control: ClockControl) = Unit

    /**
     * A read of the clock's list that failed, as its trace ([dev.kestrel.agent.loop.ClockListReading.trace]): the windows'
     * geometry and the cards' numbers only, the evaluation's evidence (plan 9C, Task 16).
     */
    fun unread(trace: String) = Unit

    companion object {
        const val REFUSAL = "Kestrel set nothing: this evaluation allows only its own test alarms."
        internal val SAFE = setOf(Tools.SCROLL, Tools.BACK, Tools.HOME, Tools.WAIT, Tools.LOOK_CLOSER, Tools.OPEN_APP)
        internal val OFF_SCREEN = setOf(ActionKind.READ_DATA, ActionKind.SETTINGS_DATA, ActionKind.DIALOGUE, ActionKind.MEMORY, ActionKind.KESTREL_RECORDS)
    }
}
