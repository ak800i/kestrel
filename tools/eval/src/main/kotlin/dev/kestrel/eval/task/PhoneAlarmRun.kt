package dev.kestrel.eval.task

import java.time.LocalDateTime

internal interface PhoneAlarmUi {
    fun now(): LocalDateTime
    fun read(): List<PhoneAlarm>?
    fun inFront(): Boolean
    fun create(alarm: PhoneAlarm, skipUi: Boolean)
    fun select(alarm: PhoneAlarm)
    fun selected(): List<PhoneAlarm>?
    fun delete()
}

internal class PhoneAlarmRun(private val store: PhoneAlarmStore, private val clock: PhoneAlarmUi) {
    fun create(alarm: PhoneAlarm, skipUi: Boolean) {
        val record = store.read()
        require(alarm.on && !alarm.specificDate && alarm.label.matches(Regex("${record.marker}[A-Za-z0-9_-]{0,12}")))
        require(record.operations.none { it.alarm == alarm })
        val before = inventory()
        check(owned(record, before).size == record.operations.size)
        val planned = record.copy(operations = record.operations + PhoneOperation(alarm, AlarmState.PLANNED))
        store.write(planned)
        require(clock.inFront())
        val creating = planned.transition(alarm, AlarmState.CREATING)
        val day = PhoneAlarms.firstRing(alarm.time, clock.now())
        require(alarm.days.isNotEmpty() || alarm.rings == day)
        clock.create(alarm, skipUi)
        val after = inventory()
        check(after.size == before.size + 1 && after.count { it == alarm } == 1)
        check(owned(creating, after).size == creating.operations.size)
        creating.transition(alarm, AlarmState.CREATED)
    }

    fun recover() {
        var record = store.read()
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
        val (test, other) = current.partition { it.label.startsWith(record.marker) }
        check(PhoneAlarms.compare(record.inventory, other, LocalDateTime.parse(record.started), clock.now()) != null) {
            "Alarm inventory mismatch. No automatic removal."
        }
        val verified = mutableMapOf<PhoneAlarm, PhoneAlarm>()
        for (card in test) {
            val operation = checkNotNull(record.operations.singleOrNull { it.alarm.copy(on = card.on) == card }) {
                "No unique recorded operation for an additional alarm."
            }
            check(operation.state in setOf(AlarmState.CREATING, AlarmState.CREATED, AlarmState.SELECTING, AlarmState.DELETING))
            check(verified.put(operation.alarm, card) == null) { "Ambiguous alarm identity." }
        }
        return verified
    }

    private fun PhoneAlarmRecord.transition(alarm: PhoneAlarm, state: AlarmState): PhoneAlarmRecord =
        copy(operations = operations.map { if (it.alarm == alarm) it.copy(state = state) else it }).also(store::write)
}
