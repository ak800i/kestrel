package dev.kestrel.app.debug

import android.provider.AlarmClock
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.AlarmDay
import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.agent.port.AlarmLead
import dev.kestrel.agent.port.ClockControl
import dev.kestrel.agent.port.EvaluationClockPolicy
import dev.kestrel.agent.port.IntentExtra
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.OperationState
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

internal class SessionClockPolicy(private val store: SettingsStore) : EvaluationClockPolicy {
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
        val until: String? = null,
    ) {
        fun matches(plan: AlarmIdentity) = label == plan.label && time == plan.time.toString() &&
            days == plan.days.map { it.value }.toSet() && first == plan.firstRing.toString() && final == plan.finalDate?.toString()

        fun usable(now: ZonedDateTime) = within(until, now)

        override fun toString() = "Grant(state=$state)"
    }

    /** A SET_TIMER of [run] that the policy recorded instead of sending it (plan 9C, decision 19). */
    @Serializable
    internal data class RecordedTimer(val run: String, val seconds: Int, val skipUi: Boolean, val label: String?) {
        /** Its length, whether it skips the clock's screen and whether it has a label, never the label's words. */
        val wire: String get() = "$seconds:${if (skipUi) "skip" else "ui"}:${if (label == null) "unlabelled" else "labelled"}"

        override fun toString() = "RecordedTimer($wire)"
    }

    /**
     * [timer] says that the active run may set a timer until [timerUntil], [timers] are the ones that it asked for. [ended]
     * is the run that the last revocation ended: its grants and timers stay, unusable without an active run, as the evidence
     * of what it did until the next run starts (the review of plan 9C). Every grant ends at its own instant, which the
     * evaluation gives with it, at most [MAX_GRANT] after the grant; a grant stored without one is never usable.
     */
    @Serializable
    internal data class State(
        val active: String?,
        val grants: List<Grant>,
        val timer: Boolean = false,
        val timers: List<RecordedTimer> = emptyList(),
        val ended: String? = null,
        val timerUntil: String? = null,
    )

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
        check(state.active == null && (state.ended != null || (state.grants.isEmpty() && !state.timer && state.timers.isEmpty())))
        controls.clear()
        traces.clear()
        store.set(KEY, State(run, emptyList()))
    }

    suspend fun grant(run: String, id: String, alarm: AlarmIdentity, until: Instant, now: Instant) = lock.withLock {
        val state = current()
        check(state.active == run && !state.timer && state.grants.none { it.id == id || it.matches(alarm) })
        require(ID.matches(id))
        requireUntil(until, now)
        val label = requireNotNull(alarm.label)
        require(Regex("K[0-9a-f]{7}[A-Za-z0-9_-]{0,17}").matches(label))
        alarm.finalDate?.let { require(alarm.days.isEmpty() && it >= alarm.firstRing) }
        val grant = Grant(
            run, id, label, alarm.time.toString(), alarm.days.map { it.value }.toSet(), alarm.firstRing.toString(), alarm.finalDate?.toString(),
            until = until.toString(),
        )
        store.set(KEY, state.copy(grants = state.grants + grant))
    }

    suspend fun grantTimer(run: String, until: Instant, now: Instant) = lock.withLock {
        val state = current()
        check(state.active == run && state.grants.isEmpty() && !state.timer)
        requireUntil(until, now)
        store.set(KEY, state.copy(timer = true, timerUntil = until.toString()))
    }

    private fun requireUntil(until: Instant, now: Instant) = require(until > now && !until.isAfter(now.plus(MAX_GRANT)))

    override suspend fun activeRun() = read()?.active

    override suspend fun dispatch(run: String, operation: String?, intent: IntentSpec, now: ZonedDateTime, send: suspend () -> ActionOutcome): ActionOutcome? = lock.withLock {
        val state = read() ?: return null
        if (run != state.active) return null
        if (operation == null) {
            // Decision 19: on an owner's phone no evaluation starts a real timer, because only its owner could stop one that
            // rings (the A71's of 2026-12-23 rang until someone dismissed it). The run's SET_TIMER is recorded instead, as it
            // came, for the timer task's check, and answered as a send that succeeded.
            if (!state.timer || !within(state.timerUntil, now) || intent.action != AlarmClock.ACTION_SET_TIMER || state.timers.size >= MAX_TIMERS) return null
            val seconds = (intent.extras[AlarmClock.EXTRA_LENGTH] as? IntentExtra.Number)?.value ?: return null
            val skipUi = (intent.extras[AlarmClock.EXTRA_SKIP_UI] as? IntentExtra.Flag)?.value == true
            val label = (intent.extras[AlarmClock.EXTRA_MESSAGE] as? IntentExtra.Text)?.value
            store.set(KEY, state.copy(timers = state.timers + RecordedTimer(run, seconds, skipUi, label)))
            return ActionOutcome(true)
        }
        val grant = state.grants.singleOrNull { it.run == run && it.id == operation && it.state == OperationState.LAUNCHING.name }
        if (grant == null || !grant.usable(now) || intent.action != "android.intent.action.SET_ALARM") return null
        // Right before the send, in the device's zone: the undated intent sets the alarm's next occurrence, which a change of
        // the zone since the authorization may have moved, and the read of the list took a while.
        val first = LocalDate.parse(grant.first)
        val time = LocalTime.parse(grant.time)
        if (AlarmDay.first(time, grant.days.map(DayOfWeek::of).toSet(), now.toLocalDateTime()) != first) return null
        if (!AlarmLead.holds(first, time, now)) return null
        send().also { if (it.done) persist(state, grant, OperationState.LAUNCHED) }
    }

    suspend fun operation(run: String): OperationState? =
        current().grants.lastOrNull { it.run == run }?.state?.let(OperationState::valueOf)

    /** The policy's whole state, read under the lock, so never in the middle of a send: the active run's, or the ended run's. */
    suspend fun status(): String = lock.withLock { describe(read()) }

    private fun describe(state: State?): String {
        if (state == null) return "clockPolicy=missing"
        val grants = state.grants.filter { it.run == (state.active ?: state.ended) }
        val operations = grants.joinToString(",") { "${it.id}:${it.state?.lowercase() ?: "none"}" }.ifEmpty { "none" }
        val timers = state.timers.filter { it.run == (state.active ?: state.ended) }.joinToString(",") { it.wire }.ifEmpty { "none" }
        return "clockPolicy=installed timerPolicy=$TIMER_POLICY active=${state.active ?: "none"} ended=${state.ended ?: "none"} operations=$operations " +
            "timer=${if (state.timer) "granted" else "none"} timers=$timers clockPath=${controls.joinToString(",") { it.name }.ifEmpty { "none" }} " +
            "clockTraces=${traces.joinToString("~").ifEmpty { "none" }}"
    }

    /**
     * Ends [run]: no grant of it can be used any more. Its grants and its timer stay as the ended run's evidence, which the
     * answer gives, read under the same lock after any send in flight. Revoking a run that is not active changes nothing.
     */
    suspend fun revoke(run: String): String = lock.withLock {
        val state = current()
        check(state.active == null || state.active == run)
        if (state.active == null) return describe(state)
        val ended = State(null, state.grants.filter { it.run == run }, state.timer, state.timers.filter { it.run == run }, ended = run, timerUntil = state.timerUntil)
        store.set(KEY, ended)
        describe(ended)
    }

    override suspend fun authorize(plan: AlarmIdentity, now: ZonedDateTime): String? = lock.withLock {
        val state = read() ?: return null
        val grant = state.grants.singleOrNull { it.run == state.active && it.state == null && it.matches(plan) && it.usable(now) } ?: return null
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
        private val ID = Regex("[A-Za-z0-9_-]{1,80}")

        /**
         * What this policy does with a granted timer, which the evaluation requires before it grants one (the review of plan
         * 9C): `record-1` records the run's SET_TIMER and never sends it (decision 19). An older build, which sends it,
         * names no such capability.
         */
        const val TIMER_POLICY = "record-1"

        /** The longest that a grant may last: the evaluation's setup and run of the task that it serves. */
        val MAX_GRANT: Duration = Duration.ofHours(1)

        // Whether [now] is not after the grant's end [until]; a grant without an end is never usable.
        private fun within(until: String?, now: ZonedDateTime) = until != null && !now.toInstant().isAfter(Instant.parse(until))

        // ClockListReading.trace's form: scrolls, numbers and fixed words, never a text of the screen.
        private val TRACE = Regex("[a-z0-9;,:^?|!-]{1,4000}")
        private const val MAX_TRACES = 8

        // The most timers that a run may ask for and the policy records; the timer task asks for one.
        private const val MAX_TIMERS = 5
    }
}
