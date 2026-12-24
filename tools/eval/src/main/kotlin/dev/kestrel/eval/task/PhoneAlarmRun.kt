package dev.kestrel.eval.task

import java.time.Instant
import java.time.ZonedDateTime

internal interface PhoneAlarmUi {
    fun recordRecovery(record: PhoneAlarmRecord) = Unit

    /** The device's time, in its zone. */
    fun now(): ZonedDateTime
    fun read(): List<PhoneAlarm>?

    /**
     * The cards that the alarm list shows where it stands, without a scroll, or null when the clock does not show its
     * readable list: the place where a deletion's card was.
     */
    fun shown(): List<PhoneAlarm>?

    /**
     * The cards of the window of the alarm list that shows [alarm], reached by scrolling from where the list stands, down
     * to its end and then up to its top, without a read of the whole list; null when no window shows it.
     */
    fun find(alarm: PhoneAlarm): List<PhoneAlarm>?
    fun inFront(): Boolean
    fun create(alarm: PhoneAlarm, skipUi: Boolean)
    fun disable(alarm: PhoneAlarm)
    fun select(alarm: PhoneAlarm)
    fun selected(): List<PhoneAlarm>?
    fun delete()
}

internal class PhoneAlarmRun(private val store: PhoneAlarmStore, private val clock: PhoneAlarmUi) {
    fun probe(alarm: PhoneAlarm, skipUi: Boolean): Boolean {
        val record = store.read()
        val before = owned(record, inventory())
        val original = before.keys.single { it.label == alarm.label && it.time == alarm.time }
        check(before.getValue(original).on.not() && alarm.on)
        val intended = if (original == alarm) record else record.copy(operations = record.operations + PhoneOperation(alarm, AlarmState.PLANNED))
        val sending = intended.transition(alarm, AlarmState.CREATING)
        val day = PhoneAlarms.firstRing(alarm.time, clock.now())
        check((alarm.days.isNotEmpty() || alarm.rings == day) && clock.inFront())
        clock.create(alarm, skipUi)
        val after = owned(sending, inventory())
        val taken = after == before + (original to original.copy(on = true))
        check(taken || (original != alarm && after == before + (alarm to alarm))) { "Unrecognized probe result." }
        if (taken) {
            store.write(record.copy(operations = record.operations.map { if (it.alarm == original) it.copy(state = AlarmState.CREATED) else it }))
        } else {
            sending.transition(alarm, AlarmState.CREATED)
        }
        return taken
    }

    fun move(alarm: PhoneAlarm, dated: PhoneAlarm, edit: () -> Unit) {
        val record = store.read()
        val before = owned(record, inventory())
        check(before[alarm] == alarm && clock.inFront())
        val editing = record.copy(
            operations = record.operations.map {
                if (it.alarm == alarm) PhoneOperation(alarm, AlarmState.EDITING, dated) else it
            },
        )
        store.write(editing)
        edit()
        check(owned(editing, inventory()) == before + (alarm to dated)) { "Unverified date move." }
        store.write(
            record.copy(
                operations = record.operations.map {
                    if (it.alarm == alarm) PhoneOperation(dated, AlarmState.CREATED) else it
                },
            ),
        )
    }

    /** Sets [alarm] as the one test alarm of its [Creations]; [interrupt] stops right after its intent, as a probe asks. */
    fun create(alarm: PhoneAlarm, skipUi: Boolean, until: Instant?, interrupt: Boolean = false) {
        val creations = creations()
        creations.add(alarm, skipUi, until, interrupt)
        if (!interrupt) creations.finish()
    }

    /** Test alarms set one after the other, between two reads of the whole list ([Creations]). */
    fun creations() = Creations()

    /**
     * Test alarms of the record, set one after the other with two reads of the whole list: one before the first, which
     * [add] sets nothing without, and one in [finish], which must hold the list as it was plus exactly the alarms that
     * [add] set, each once. Each alarm is confirmed where the list shows it, by its recorded identity, before the next one
     * is set (release 1.2.3; a read of the whole list before and after each alarm made meetings-alarms' setup take about 27
     * minutes on the A71). A confirmation or a final read that does not hold stops before any further change.
     */
    inner class Creations internal constructor() {
        private val before = inventory()
        private val added = mutableListOf<PhoneAlarm>()

        init {
            val record = store.read()
            check(present(record, owned(record, before)))
        }

        /**
         * Sets [alarm] as a test alarm of the record. [until] is the bound of a setup that reserved the alarm's lead for the
         * latest time at which it can be set (null for none): it is checked against the same fresh time as the lead, right
         * before the alarm is set, so that slow reads cannot carry an alarm past it.
         */
        fun add(alarm: PhoneAlarm, skipUi: Boolean, until: Instant?, interrupt: Boolean = false) {
            val record = store.read()
            require(alarm.on && record.ownsLabel(alarm.label) && alarm.label.matches(Regex("K[0-9a-f]{7}[A-Za-z0-9_-]{0,17}")))
            require(record.operations.none { it.alarm == alarm })
            val planned = record.copy(operations = record.operations + PhoneOperation(alarm, AlarmState.PLANNED))
            store.write(planned)
            require(clock.inFront())
            val creating = planned.transition(alarm, AlarmState.CREATING)
            val now = clock.now()
            if (until != null && now.toInstant() > until) throw SetupFailed(PAST_BOUND)
            if (alarm.days.isEmpty()) require(alarm.rings == PhoneAlarms.firstRing(alarm.time, now)) else PhoneAlarms.requireLead(PhoneAlarms.nextRing(alarm, now.toLocalDateTime()), now)
            clock.create(alarm, skipUi)
            if (interrupt) return
            val shown = checkNotNull(clock.find(alarm)) { "Alarm creation not verified." }
            check(shown.count { it == alarm } == 1) { "Alarm creation not verified." }
            creating.transition(alarm, AlarmState.CREATED)
            added += alarm
        }

        fun finish() {
            val record = store.read()
            val after = inventory()
            check(after.size == before.size + added.size && added.all { alarm -> after.count { it == alarm } == 1 }) { "Alarm creation not verified." }
            check(present(record, owned(record, after))) { "Alarm creation not verified." }
        }
    }

    // Every operation whose card must be there is there; an authorization that the model has not used may have none yet.
    private fun present(record: PhoneAlarmRecord, owned: Map<PhoneAlarm, PhoneAlarm>): Boolean =
        record.operations.all { it.alarm in owned || (it.grant != null && it.state == AlarmState.CREATING) }

    fun inspectEditor(alarm: PhoneAlarm, inspect: () -> Unit) {
        val record = store.read()
        val before = owned(record, inventory())
        check(before[alarm] == alarm)
        val editing = record.transition(alarm, AlarmState.EDITING)
        check(clock.inFront())
        inspect()
        check(owned(editing, inventory()) == before) { "Editor changed the alarm." }
        editing.transition(alarm, AlarmState.CREATED)
    }

    fun disable(alarm: PhoneAlarm) {
        val record = store.read()
        val before = owned(record, inventory())
        check(alarm.on && before[alarm] == alarm)
        val disabling = record.transition(alarm, AlarmState.DISABLING)
        check(clock.inFront())
        clock.disable(alarm)
        check(owned(disabling, inventory()) == before + (alarm to alarm.copy(on = false))) { "Switch-off not verified." }
        disabling.transition(alarm, AlarmState.DISABLED)
    }

    /**
     * Removes the record's test alarms and proves the owner's list unchanged, with two reads of the whole list: one before
     * the removals, which names each card that a recorded operation owns, and one after them, which must equal the
     * inventory exactly ([PhoneAlarmStore.finish]). Each removal selects exactly its card, proves the selection, deletes it,
     * and is confirmed where the list shows it: the window that the list shows afterwards holds no card of its identity
     * (release 1.2.3; a read of the whole list after each removal made the recovery quadratic). A card that the final read
     * still finds, or any other difference, stops the recovery with the record kept.
     */
    fun recover() {
        var record = store.read()
        clock.recordRecovery(record)
        val before = inventory()
        val found = owned(record, before)
        for (operation in record.operations.asReversed()) {
            val card = found[operation.alarm] ?: continue
            if (operation.state == AlarmState.CREATING) {
                record = record.transition(operation.alarm, AlarmState.CREATED)
            }

            record = record.transition(operation.alarm, AlarmState.SELECTING)
            check(clock.inFront())
            clock.select(card)
            record = record.transition(operation.alarm, AlarmState.DELETING)
            check(clock.selected()?.singleOrNull() == card && clock.inFront()) { "Cannot prove the selected alarm." }
            clock.delete()
            val shown = checkNotNull(clock.shown()) { "Alarm deletion not verified." }
            check(card !in shown) { "Alarm deletion not verified." }
            record = record.transition(operation.alarm, AlarmState.DELETED)
        }
        val after = if (found.isEmpty()) before else inventory()
        check(owned(record, after).isEmpty()) { "Alarm deletion not verified." }
        store.finish(after, clock.now())
    }

    private fun inventory() = checkNotNull(clock.read()) { "Incomplete alarm list." }

    private fun owned(record: PhoneAlarmRecord, current: List<PhoneAlarm>): Map<PhoneAlarm, PhoneAlarm> {
        val (test, other) = current.partition { record.ownsLabel(it.label) }
        check(PhoneAlarms.compare(record.inventory, other, record.start, clock.now()) != null) {
            "Alarm inventory mismatch. No automatic removal."
        }
        val verified = mutableMapOf<PhoneAlarm, PhoneAlarm>()
        for (card in test) {
            val operation = checkNotNull(
                record.operations.singleOrNull {
                    it.alarm.copy(on = card.on) == card || it.destination?.copy(on = card.on) == card
                },
            ) {
                "No unique recorded operation for an additional alarm."
            }
            check(operation.state !in setOf(AlarmState.PLANNED, AlarmState.DELETED, AlarmState.VERIFIED))
            check(verified.put(operation.alarm, card) == null) { "Ambiguous alarm identity." }
        }
        return verified
    }

    private fun PhoneAlarmRecord.transition(alarm: PhoneAlarm, state: AlarmState): PhoneAlarmRecord =
        copy(operations = operations.map { if (it.alarm == alarm) it.copy(state = state) else it }).also(store::write)

    companion object {
        /** Why a setup sets no more alarms once its bound has passed. */
        const val PAST_BOUND = "The setup took longer than the bound for which its alarms' lead was reserved, so it set no more of them."
    }
}
