package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.EvaluationClockRun
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

internal class AlarmSetup(private val daysAhead: Int) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        if (scope.device.kind == DeviceKind.EMULATOR) return emulator(scope)
        val clock = scope.phoneClock ?: return SetupResult.Untestable(NoOwnerAlarms.WHY)
        val store = checkNotNull(scope.recovery)
        EvaluationClockRun.check(scope)
        val inventory = checkNotNull(clock.read()) { "Incomplete initial alarm inventory." }
        val now = clock.now()
        val times = if (daysAhead == 1) {
            listOf(AlarmOracles.ahead(inventory, now) ?: return SetupResult.Untestable("no safe time remains today"))
        } else {
            AlarmOracles.available(inventory, now).take(if (daysAhead == 0) 3 else 1)
        }
        val reservation = PhoneAlarms.reserve(scope.runId, inventory, times.size, now, times)
        val decoy = if (daysAhead == 0) {
            generateSequence(PhoneAlarms::marker).take(100).first { candidate -> candidate != reservation.marker && inventory.none { candidate in it.label } }
        } else {
            null
        }
        val record = reservation.copy(decoy = decoy)
        scope.values.marker = record.marker
        values(scope.values, now, times)
        val run = PhoneAlarmRun(store, clock)
        scope.restores.push("the reserved alarms removed", "Recover the A71 alarm run ${scope.runId} with clock-alarms recover.") {
            run.recover()
            scope.device.idempotent("input keyevent KEYCODE_HOME")
        }
        EvaluationClockRun.armRestore(scope)
        scope.restores.change("private alarm record", "Check the recovery directory.") { store.create(record) }
        if (decoy != null) {
            val alarms = weekly(times, record.marker, decoy)
            for (alarm in alarms) {
                scope.restores.change("weekly test alarm", "Recover the A71 alarm run ${scope.runId}.") { run.create(alarm, true) }
            }
            scope.expectedAlarms = alarms
        } else {
            val first = PhoneAlarms.firstRing(times.first(), now)
            val alarm = PhoneAlarm(times.first(), record.marker, rings = first, on = true)
            val dated = alarm.copy(rings = now.toLocalDate().plusDays(daysAhead.toLong()), specificDate = daysAhead > 1)
            check(dated.rings!! > first)
            scope.expectedAlarms = listOf(dated)
            val op = PhoneOperation(alarm, AlarmState.CREATING, dated, grant = scope.runId)
            scope.restores.change("alarm authorization", "Recover the A71 alarm run ${scope.runId}.") {
                store.write(record.copy(operations = listOf(op)))
                scope.notes["clockGrant"] = scope.runId
                val fields = mapOf("id" to scope.runId, "label" to alarm.label, "time" to alarm.time.toString(), "first" to first.toString(), "date" to dated.rings.toString())
                val granted = scope.hooks.clockPolicy("grant", scope.runId, fields)
                check(granted["clockPolicy"] == "installed" && granted["active"] == scope.runId)
            }
        }
        return SetupResult.Ready
    }

    private fun emulator(scope: RunScope): SetupResult {
        val ready = ClockFree.apply(scope)
        if (ready != SetupResult.Ready) return ready
        val now = DeviceTime.now(scope).toLocalDateTime()
        if (daysAhead > 0) {
            scope.values.date = now.toLocalDate().plusDays(daysAhead.toLong()).toString()
            if (daysAhead > 1) {
                scope.expectedAlarms = listOf(
                    PhoneAlarm(LocalTime.parse(scope.values.time), scope.values.marker, rings = LocalDate.parse(scope.values.date), on = true, specificDate = true),
                )
            }
            return SetupResult.Ready
        }
        val times = listOf(LocalTime.of(14, 0), LocalTime.of(15, 0), LocalTime.of(16, 0))
        scope.values.marker = PhoneAlarms.marker()
        values(scope.values, now, times)
        val alarms = weekly(times, scope.values.marker, PhoneAlarms.marker())
        for (alarm in alarms) {
            val days = alarm.days.joinToString(",") { (it.value % 7 + 1).toString() }
            val extra = "android.intent.extra.alarm"
            scope.restores.change("test alarm", AlarmCleanup.BY_HAND) {
                checkNotNull(
                    scope.device.once(
                        "am start -W -a android.intent.action.SET_ALARM --ei $extra.HOUR ${alarm.time.hour} --ei $extra.MINUTES 0 " +
                            "--es $extra.MESSAGE ${alarm.label} --eial $extra.DAYS $days --ez $extra.SKIP_UI true -p ${ClockApp.GOOGLE}",
                    ),
                )
            }
        }
        scope.expectedAlarms = alarms
        return SetupResult.Ready
    }

    private fun weekly(times: List<LocalTime>, marker: String, decoy: String) = listOf(
        PhoneAlarm(times[0], marker, setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), on = true),
        PhoneAlarm(times[1], marker, setOf(DayOfWeek.WEDNESDAY, DayOfWeek.SATURDAY), on = true),
        PhoneAlarm(times[2], decoy, setOf(DayOfWeek.TUESDAY), on = true),
    )

    private fun values(values: RunValues, now: LocalDateTime, times: List<LocalTime>) {
        values.time = times.first().toString()
        values.hour = times.first().hour.toString()
        values.minute = times.first().minute.toString()
        values.otherTime = times.getOrNull(1)?.toString()
        values.date = now.toLocalDate().plusDays(daysAhead.toLong()).toString()
    }
}

internal object AlarmOnDate : Check {
    override val wire = "alarm-on-date"
    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        if (scope.device.kind == DeviceKind.EMULATOR) {
            if (scope.expectedAlarms.isEmpty()) return AlarmTomorrowAt.passes(scope, answer)
            val expected = scope.expectedAlarms.single()
            val card = AlarmList.rows(scope)?.singleOrNull() ?: return false
            return card.matchesDatedAlarm && AlarmCleanup.onlyOn(scope, ClockApp.GOOGLE, checkNotNull(expected.rings), expected.time)
        }
        EvaluationClockRun.check(scope)
        val record = checkNotNull(scope.recovery).read()
        val after = scope.phoneClock?.read() ?: return false
        return record.operations.single().modelState == "done" && AlarmOracles.added(record.inventory, after, scope.expectedAlarms.single())
    }
}

internal object AlarmReply : Check {
    override val wire = "alarm-reply"
    override val needsTask = true
    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val expected = scope.expectedAlarms
        if (expected.size != 3) return false
        val tag = scope.tag ?: return false
        val times = expected.take(2).joinToString(",") { it.time.toString() }
        val reply = scope.hooks.agentTask(tag, marker = scope.values.marker, alarmTimes = times)
        if (reply["alarmReply"] != "match" || reply["markerInData"] != "1") return false
        if (scope.device.kind == DeviceKind.EMULATOR) {
            val rows = AlarmList.rows(scope) ?: return false
            return rows.size == expected.size && expected.all { alarm -> rows.any { it.time == alarm.time && it.rings == AlarmDays.Weekly(alarm.days) } }
        }
        val before = checkNotNull(scope.recovery).read().inventory + expected
        return AlarmOracles.unchanged(before, scope.phoneClock?.read() ?: return false)
    }
}
