package dev.kestrel.agent.loop.clock

import dev.kestrel.agent.loop.ClockWindow
import dev.kestrel.agent.port.AlarmDay
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.tools.AlarmPlan
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

internal interface ClockApp {
    val packageName: String
    val order: ListOrder
    val maxAlarms: Int?
    val maxSteps: Int
    fun window(screen: ScreenSnapshot, today: LocalDate): ClockWindow?
    fun alarmList(screen: ScreenSnapshot): ScreenElement?
    fun storedLabel(label: String?): String?
    fun takes(cards: Collection<ClockCard>, plan: FiringPlan): List<ClockCard>
    fun step(screen: ScreenSnapshot, alarm: ClockAlarm): ClockStep
    fun leave(screen: ScreenSnapshot): ClockStep.Press?
}

internal enum class ListOrder { BY_TIME, AS_ARRANGED }

internal enum class ClockCapability { READ, CHECK, MOVE }

internal class RegisteredClock(val app: ClockApp, val capabilities: Set<ClockCapability>) {
    val canCheck = ClockCapability.READ in capabilities && ClockCapability.CHECK in capabilities

    fun canSet(plan: AlarmPlan): Boolean =
        canCheck && (plan !is AlarmPlan.OnDate || ClockCapability.MOVE in capabilities)
}

internal object ClockApps {
    private val registered = listOf(
        RegisteredClock(GoogleClock, ClockCapability.entries.toSet()),
        RegisteredClock(SamsungClock, emptySet()),
    ).associateBy { it.app.packageName }

    fun of(packageName: String?): RegisteredClock? = registered[packageName]
}

/** No Samsung operation is permitted until the corresponding screen rules have been verified. */
internal object SamsungClock : ClockApp {
    override val packageName = "com.sec.android.app.clockpackage"
    override val order = ListOrder.AS_ARRANGED
    override val maxAlarms = 50
    override val maxSteps = 0
    override fun window(screen: ScreenSnapshot, today: LocalDate): ClockWindow? = null
    override fun alarmList(screen: ScreenSnapshot): ScreenElement? = null
    override fun storedLabel(label: String?): String? = error("The alarm label rule is not verified")
    override fun takes(cards: Collection<ClockCard>, plan: FiringPlan): List<ClockCard> = error("The alarm intent rule is not verified")
    override fun step(screen: ScreenSnapshot, alarm: ClockAlarm) = ClockStep.Lost(ClockWords.NOT_LISTED)
    override fun leave(screen: ScreenSnapshot): ClockStep.Press? = null
}

internal data class FiringPlan(val time: LocalTime, val label: String?, val days: Set<DayOfWeek>, val next: LocalDate, val date: LocalDate?) {
    override fun toString() = "FiringPlan(label=${label?.length ?: 0} chars, days=${days.size})"

    companion object {
        fun of(asked: AlarmPlan.Asked, storedLabel: String?, at: LocalDateTime): FiringPlan {
            val first = AlarmDay.next(asked.time, at)
            val next = if (asked.days.isEmpty()) first else (0L..6L).map(first::plusDays).first { it.dayOfWeek in asked.days }
            return FiringPlan(asked.time, storedLabel, asked.days, next, asked.date)
        }
    }
}

internal data class ClockAlarm(
    val time: LocalTime,
    val label: String?,
    val date: LocalDate,
    val next: LocalDate,
    val today: LocalDate,
    val existed: List<ClockCard> = emptyList(),
) {
    override fun toString() = "ClockAlarm(label=${label?.length ?: 0} chars, existed=${existed.size})"
}

/** Null days means a weekly alarm whose days cannot be read. Empty days means a one-time alarm. */
internal data class ClockCard(
    val time: LocalTime,
    val label: String?,
    val days: Set<DayOfWeek>?,
    val on: Boolean,
    val rings: LocalDate? = null,
    val specificDate: Boolean = false,
) {
    val repeats: Boolean get() = days != emptySet<DayOfWeek>()

    override fun toString() = "ClockCard(label=${label?.length ?: 0} chars, days=${days?.size ?: "unread"}, on=$on)"
}

internal sealed interface ClockStep {
    data class Press(val element: ScreenElement, val what: String, val saves: Boolean = false) : ClockStep
    data class Scroll(val list: ScreenElement, val direction: Direction) : ClockStep
    data object Moved : ClockStep
    data class Lost(val why: String) : ClockStep
}

internal class ClockSearch(private val app: ClockApp) {
    private val ends = mutableSetOf<Direction>()

    fun direction(suggested: Direction): Direction? = when (app.order) {
        ListOrder.BY_TIME -> suggested.takeUnless { it in ends }
        ListOrder.AS_ARRANGED -> listOf(Direction.DOWN, Direction.UP).firstOrNull { it !in ends }
    }

    fun reachedEnd(direction: Direction) {
        ends += direction
    }
}
