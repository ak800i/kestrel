package dev.kestrel.agent.port

import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.ActionKind
import dev.kestrel.safety.Proposal
import dev.kestrel.screen.model.ScreenSnapshot
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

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

/**
 * The evaluation's lead time on an owner's phone (plan 9C, decision 8): an alarm rings at least [LEAD] of elapsed time
 * after now, in the device's zone. A local time that a change of time skips or repeats has no single instant, so it never
 * has the lead.
 */
object AlarmLead {
    val LEAD: Duration = Duration.ofHours(3)

    /** When [time] on [date] happens in [zone], or null when the zone's change of time skips it or repeats it. */
    fun instant(date: LocalDate, time: LocalTime, zone: ZoneId): Instant? {
        val local = date.atTime(time)
        return zone.rules.getValidOffsets(local).singleOrNull()?.let { local.toInstant(it) }
    }

    fun holds(date: LocalDate, time: LocalTime, now: ZonedDateTime): Boolean =
        instant(date, time, now.zone)?.let { !Duration.between(now.toInstant(), it).minus(LEAD).isNegative } == true
}

interface EvaluationClockPolicy {
    /**
     * Whether [proposal] may run on [screen] while [clocks] are the clock apps (the resolved one and every registered one):
     * one that acts on no screen, such as a read of data, a question or an intent of the data tools, whose clock intents
     * [dispatch] decides, always; a move that changes nothing, always; any other action only when it cannot reach a clock.
     * An action on an element reaches a clock when the element or its window belongs to one, also a clock window that is
     * not the active one, as in split screen; an action without a target reaches one while any clock window shows.
     */
    fun allowsScreenAction(proposal: Proposal, screen: ScreenSnapshot, clocks: Set<String>): Boolean {
        if (proposal.kind in OFF_SCREEN || proposal.tool in SAFE) return true
        fun windowPackage(id: Int) = screen.windows.firstOrNull { it.id == id }?.packageName
        val target = proposal.targetKey?.let(screen::element)
        val reached = if (target != null) listOf(target.packageName, windowPackage(target.windowId)) else screen.windows.map { it.packageName }
        return reached.none { it in clocks }
    }

    /**
     * Authorizes [plan] once, when the active run holds a grant of it in every field that has not ended and its first ring
     * keeps the lead, by the policy's own time.
     */
    suspend fun authorize(plan: AlarmIdentity): String?
    suspend fun activeRun(): String?

    /**
     * Sends [intent] when the active run [run] may, by the policy's own time, which it reads right before the send (the
     * review of 23cca8b1..3f03015e): a caller's earlier time could carry a send past its grant's end.
     */
    suspend fun dispatch(run: String, operation: String?, intent: IntentSpec, send: suspend () -> ActionOutcome): ActionOutcome?
    suspend fun advance(id: String, state: OperationState): Boolean
    suspend fun moving(id: String): Boolean

    /**
     * Runs [act], one press of the move's editor for operation [id], only while the operation is moving and its grant has
     * not ended, by the policy's own time (the review of plan 9C's round 5): the policy decides after every wait before the
     * press and holds its lock until [act] returns, so that a revocation waits for a press in flight. [act]'s check, which
     * the press asks right before Android gets it, says whether the grant still holds. Null, without pressing, otherwise.
     */
    suspend fun press(id: String, act: suspend (allows: () -> Boolean) -> ActionOutcome): ActionOutcome?
    fun observed(control: ClockControl) = Unit

    /**
     * A read of the clock's list that failed, as its trace ([dev.kestrel.agent.loop.ClockListReading.trace]): the windows'
     * geometry and the cards' numbers only, the evaluation's evidence (plan 9C, Task 16).
     */
    fun unread(trace: String) = Unit

    companion object {
        const val REFUSAL = "Kestrel set nothing: this evaluation allows only its own test alarms."
        internal val SAFE = Tools.WAITS + setOf(Tools.SCROLL, Tools.BACK, Tools.HOME, Tools.LOOK_CLOSER, Tools.OPEN_APP)
        internal val OFF_SCREEN = setOf(
            ActionKind.READ_DATA, ActionKind.SETTINGS_DATA, ActionKind.FETCH_URL, ActionKind.SEARCH_WEB, ActionKind.DIALOGUE, ActionKind.MEMORY,
            ActionKind.KESTREL_RECORDS, ActionKind.MOVE_FILE, ActionKind.DELETE_FILE, ActionKind.OPEN_FILE, ActionKind.INSTALL_APK,
        )
    }
}
