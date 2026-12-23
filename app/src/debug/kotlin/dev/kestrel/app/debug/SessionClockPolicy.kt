package dev.kestrel.app.debug

import android.os.SystemClock
import android.provider.AlarmClock
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.agent.port.AlarmLead
import dev.kestrel.agent.port.ClockControl
import dev.kestrel.agent.port.EvaluationClockPolicy
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.OperationState
import dev.kestrel.datatools.clock.ClockIntents
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

internal class SessionClockPolicy(private val store: SettingsStore, private val elapsed: () -> Long = SystemClock::elapsedRealtime) : EvaluationClockPolicy {
    @Serializable
    internal data class Grant(
        val run: String,
        val id: String,
        val label: String,
        val time: String,
        val days: Set<Int>,
        val first: String,
        val final: String?,
        val state: String? = null,
    ) {
        fun matches(plan: AlarmIdentity) = label == plan.label && time == plan.time.toString() &&
            days == plan.days.map { it.value }.toSet() && first == plan.firstRing.toString() && final == plan.finalDate?.toString()

        override fun toString() = "Grant(state=$state)"
    }

    internal enum class Timer { READY, USED }

    /** [sent] is when Kestrel sent the run's timer, `<from>-<to>` in ms of the elapsed clock that the clock's timers use. */
    @Serializable
    internal data class State(val active: String?, val grants: List<Grant>, val timer: Timer? = null, val sent: String? = null)

    private val lock = Mutex()
    private val controls = java.util.concurrent.CopyOnWriteArrayList<ClockControl>()

    // The traces of the run's failed clock reads (plan 9C, Task 16): geometry and numbers only, by their one form.
    private val traces = java.util.concurrent.CopyOnWriteArrayList<String>()

    override fun unread(trace: String) {
        if (TRACE.matches(trace) && traces.size < MAX_TRACES) traces += trace
    }

    override fun observed(control: ClockControl) {
        if (controls.size < 60) controls += control
    }
    private suspend fun read() = (store.read(KEY) as? StoredSetting.Value)?.value
    private suspend fun current() = checkNotNull(read()) { "Missing evaluation clock policy." }

    suspend fun installed() = read() != null
    suspend fun install() = lock.withLock {
        check(store.read(KEY) == StoredSetting.Absent)
        store.set(KEY, State(null, emptyList()))
    }

    suspend fun start(run: String) = lock.withLock {
        require(ID.matches(run))
        val state = current()
        check(state.active == null && state.grants.isEmpty() && state.timer == null)
        controls.clear()
        traces.clear()
        store.set(KEY, state.copy(active = run))
    }

    suspend fun grant(run: String, id: String, alarm: AlarmIdentity) = lock.withLock {
        val state = current()
        check(state.active == run && state.timer == null && state.grants.none { it.id == id || it.matches(alarm) })
        require(ID.matches(id))
        val label = requireNotNull(alarm.label)
        require(Regex("K[0-9a-f]{7}[A-Za-z0-9_-]{0,17}").matches(label))
        alarm.finalDate?.let { require(alarm.days.isEmpty() && it >= alarm.firstRing) }
        val grant = Grant(run, id, label, alarm.time.toString(), alarm.days.map { it.value }.toSet(), alarm.firstRing.toString(), alarm.finalDate?.toString())
        store.set(KEY, state.copy(grants = state.grants + grant))
    }

    suspend fun grantTimer(run: String) = lock.withLock {
        val state = current()
        check(state.active == run && state.grants.isEmpty() && state.timer == null)
        store.set(KEY, state.copy(timer = Timer.READY))
    }

    override suspend fun activeRun() = read()?.active

    override suspend fun dispatch(run: String, operation: String?, intent: IntentSpec, now: ZonedDateTime, send: suspend () -> ActionOutcome): ActionOutcome? = lock.withLock {
        val state = read() ?: return null
        if (run != state.active) return null
        if (operation == null) {
            // The grant is for the five-minute timer, which a label does not change (plan 9C, Task 22).
            val unlabelled = intent.copy(packageName = null, extras = intent.extras - AlarmClock.EXTRA_MESSAGE)
            if (state.timer != Timer.READY || unlabelled != ClockIntents.timer(300, null)) return null
            store.set(KEY, state.copy(timer = Timer.USED))
            val from = elapsed()
            // Recorded also when the outcome is unconfirmed: the clock may have started the timer all the same.
            return send().also { store.set(KEY, state.copy(timer = Timer.USED, sent = "$from-${elapsed()}")) }
        }
        val grant = state.grants.singleOrNull { it.run == run && it.id == operation && it.state == OperationState.LAUNCHING.name }
        if (grant == null || intent.action != "android.intent.action.SET_ALARM") return null
        // The lead is checked again in the device's zone right before the send: the read of the list took a while.
        if (!AlarmLead.holds(LocalDate.parse(grant.first), LocalTime.parse(grant.time), now)) return null
        send().also { if (it.done) persist(state, grant, OperationState.LAUNCHED) }
    }

    suspend fun operation(run: String): OperationState? =
        current().grants.lastOrNull { it.run == run }?.state?.let(OperationState::valueOf)

    suspend fun status(): String {
        val state = read() ?: return "clockPolicy=missing"
        val grants = state.grants.filter { it.run == state.active }
        val operations = grants.joinToString(",") { "${it.id}:${it.state?.lowercase() ?: "none"}" }.ifEmpty { "none" }
        val timer = state.sent?.let { "sent:$it" } ?: state.timer?.name?.lowercase() ?: "none"
        return "clockPolicy=installed active=${state.active ?: "none"} operations=$operations timer=$timer " +
            "clockPath=${controls.joinToString(",") { it.name }.ifEmpty { "none" }} clockTraces=${traces.joinToString("~").ifEmpty { "none" }}"
    }

    suspend fun revoke(run: String) = lock.withLock {
        val state = current()
        check(state.active == null || state.active == run)
        store.set(KEY, State(null, state.grants.filterNot { it.run == run }))
    }

    override suspend fun authorize(plan: AlarmIdentity, now: ZonedDateTime): String? = lock.withLock {
        val state = read() ?: return null
        val grant = state.grants.singleOrNull { it.run == state.active && it.state == null && it.matches(plan) } ?: return null
        if (!AlarmLead.holds(plan.firstRing, plan.time, now)) return null
        persist(state, grant, OperationState.LAUNCHING)
        grant.id
    }

    override suspend fun advance(id: String, state: OperationState): Boolean = lock.withLock {
        val record = read() ?: return false
        val grant = record.grants.singleOrNull { it.run == record.active && it.id == id } ?: return false
        val previous = grant.state?.let(OperationState::valueOf) ?: return false
        val valid = when (state) {
            OperationState.LAUNCHING -> false
            OperationState.LAUNCHED -> previous == OperationState.LAUNCHING
            OperationState.MOVING -> previous == OperationState.LAUNCHED && grant.final != null
            OperationState.SAVED -> previous == OperationState.MOVING
            OperationState.DONE -> previous in setOf(OperationState.LAUNCHED, OperationState.MOVING, OperationState.SAVED)
        }
        if (valid) persist(record, grant, state)
        valid
    }

    private suspend fun persist(state: State, grant: Grant, next: OperationState) {
        store.set(KEY, state.copy(grants = state.grants.map { if (it.id == grant.id) grant.copy(state = next.name) else it }))
    }

    override suspend fun moving(id: String): Boolean {
        val state = read() ?: return false
        return state.grants.any { it.run == state.active && it.id == id && it.state == OperationState.MOVING.name }
    }

    companion object {
        val KEY = SettingKey("evaluation-clock", State.serializer(), State(null, emptyList()))
        val OWNER_PHONE = SettingKey("evaluation-owner-phone", Boolean.serializer(), true)
        private val ID = Regex("[A-Za-z0-9_-]{1,80}")

        // ClockListReading.trace's form: scrolls, numbers and fixed words, never a text of the screen.
        private val TRACE = Regex("[a-z0-9;,:^?|!-]{1,4000}")
        private const val MAX_TRACES = 8
    }
}
