package dev.kestrel.eval.task

import java.time.Instant
import java.time.ZonedDateTime

internal interface PhoneAlarmUi {
    fun recordRecovery(record: PhoneAlarmRecord) = Unit

    /** The device's time, in its zone. */
    fun now(): ZonedDateTime
    fun read(): List<PhoneAlarm>?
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

    /**
     * Sets [alarm] as a test alarm of the record. [until] is the bound of a setup that reserved the alarm's lead for the
     * latest time at which it can be set (null for none): it is checked against the same fresh time as the lead, after the
     * read of the whole list, right before the alarm is set, so that a slow read cannot carry an alarm past it.
     */
    fun create(alarm: PhoneAlarm, skipUi: Boolean, until: Instant?, interrupt: Boolean = false) {
        val record = store.read()
        require(alarm.on && record.ownsLabel(alarm.label) && alarm.label.matches(Regex("K[0-9a-f]{7}[A-Za-z0-9_-]{0,17}")))
        require(record.operations.none { it.alarm == alarm })
        val before = inventory()
        check(present(record, owned(record, before)))
        val planned = record.copy(operations = record.operations + PhoneOperation(alarm, AlarmState.PLANNED))
        store.write(planned)
        require(clock.inFront())
        val creating = planned.transition(alarm, AlarmState.CREATING)
        val now = clock.now()
        if (until != null && now.toInstant() > until) throw SetupFailed(PAST_BOUND)
        if (alarm.days.isEmpty()) require(alarm.rings == PhoneAlarms.firstRing(alarm.time, now)) else PhoneAlarms.requireLead(PhoneAlarms.nextRing(alarm, now.toLocalDateTime()), now)
        clock.create(alarm, skipUi)
        if (interrupt) return
        val after = inventory()
        check(after.size == before.size + 1 && after.count { it == alarm } == 1)
        check(present(creating, owned(creating, after)))
        creating.transition(alarm, AlarmState.CREATED)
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

    fun recover() {
        var record = store.read()
        clock.recordRecovery(record)
        var current = inventory()
        for (operation in record.operations.asReversed()) {
            val found = owned(record, current)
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
            current = inventory()
            val remaining = owned(record, current)
            check(operation.alarm !in remaining && remaining == found - operation.alarm) { "Alarm deletion not verified." }
            record = record.transition(operation.alarm, AlarmState.DELETED)
        }
        store.finish(current, clock.now())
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
