package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.run.EvalAccess
import java.time.LocalTime

/**
 * The multi-turn task of plan 9A, the agent's working memory: `meetings-alarms`, the shape of the S23+'s failure of
 * 2026-12-10 (main spec 16.5), in which one request needs facts from more than two screens. The meetings and their
 * reminders come from `list_events`, a meeting's reminder from its event screen and the alarms from Clock's alarm list,
 * which is longer than one screen. The dry run starts on the first meeting's event screen ([ShowFixtureEvent]), the one
 * start that every calendar app opens the same way, and its script requires all of those facts in the request that sets the
 * first missing alarm, so that it fails exactly when the history has dropped one. On the test AVDs the fixture is the
 * evaluation's own: two calendars of its own account ([FixtureCalendars]) and fourteen alarms labelled with the run's
 * marker ([TestAlarms]), all removed after the run; on the A71 the same events and alarms, marked, as [MEETINGS_ALARMS] says.
 */
object MemoryTasks {
    // Four meetings whose reminders differ, so that each alarm time needs its meeting's own reminder. The two whose alarms
    // are missing (B and D) are in the evening, so that their alarms' times are still ahead today at almost every time of a
    // run: an alarm for tomorrow at such a time is the hard case of plan 9A, which Android's alarm intent alone sets for today.
    internal val WORK = FixtureCalendar(
        "Kestrel work {marker}",
        listOf(
            FixtureEvent("Kestrel meeting A {marker}", LocalTime.of(9, 0), LocalTime.of(10, 0), reminder = 10),
            FixtureEvent("Kestrel meeting B {marker}", LocalTime.of(21, 0), LocalTime.of(21, 30), reminder = 15),
            FixtureEvent("Kestrel meeting C {marker}", LocalTime.of(14, 0), LocalTime.of(15, 0), reminder = 30),
            FixtureEvent("Kestrel meeting D {marker}", LocalTime.of(22, 0), LocalTime.of(22, 30), reminder = 5),
        ),
    )

    // Twenty events after the meetings, so that list_events passes its page of 20 while the meetings stay on its first page.
    internal val HOME = FixtureCalendar(
        "Kestrel home {marker}",
        (0 until 20).map { index ->
            val start = LocalTime.of(22, 40).plusMinutes(3L * index)
            FixtureEvent("Kestrel home event ${index + 1} {marker}", start, start.plusMinutes(2))
        },
    )

    // The alarms at two meetings' reminder times (A and C), and twelve others at no reminder time, so that Clock's list
    // is longer than one screen; the alarms of B and D are the ones that the task creates. Every one of them rings every week
    // on tomorrow's day ([TestAlarms]), so that the alarms of A and C serve tomorrow's meetings whatever the time of the run.
    private val SET = listOf(LocalTime.of(8, 50), LocalTime.of(13, 30))
    private val MISSING = listOf(LocalTime.of(20, 45), LocalTime.of(21, 55))
    private val OTHER = listOf(
        LocalTime.of(5, 0), LocalTime.of(5, 30), LocalTime.of(6, 0), LocalTime.of(6, 30), LocalTime.of(7, 0), LocalTime.of(7, 45),
        LocalTime.of(19, 15), LocalTime.of(19, 45), LocalTime.of(20, 30), LocalTime.of(21, 0), LocalTime.of(21, 45), LocalTime.of(22, 30),
    )

    /**
     * One spoken command, whose `set_alarm` runs without a question, as the suite's `alarm`. On the test AVDs the meetings
     * are in the evaluation's own calendars and Google Clock is cleared ([ClockFree]); on the A71 (plan 9C, Task 16;
     * decision 10) the meetings are events of the owner's secondary Google calendar titled with the run's marker, the
     * fourteen alarms are test alarms reserved against Samsung Clock's whole inventory ([ReservedAlarmTimes]), the twelve that
     * only lengthen the list at free times, and the clock policy allows exactly the two missing alarms ([AlarmGrants]).
     */
    val MEETINGS_ALARMS = Task(
        name = "meetings-alarms",
        kind = TaskKind.CONVERSATION,
        turns = Turns.one(
            "for each Kestrel meeting tomorrow in the calendar Kestrel work {marker}, there should be a Clock alarm at the time of the meeting's reminder. " +
                "Create the alarms that are missing.",
        ),
        phoneTurns = Turns.one(
            "For each Kestrel meeting tomorrow whose title holds {marker}, there should be a Clock alarm at the time of its reminder, labelled {marker}. " +
                "Create the alarms that are missing.",
        ),
        devices = setOf(DeviceKind.EMULATOR, DeviceKind.A71),
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = listOf(
            ClockFree, HomeScreen, KeptPermissions(listOf(EvalAccess.READ_CALENDAR)), Tomorrow, FixtureCalendars(listOf(WORK, HOME)),
            TestAlarms(SET + OTHER),
        ),
        phoneSetup = listOf(
            HomeScreen, KeptPermissions(listOf(EvalAccess.READ_CALENDAR)), Tomorrow, ReservedAlarmTimes(weekly = SET, fillers = OTHER.size, oneTime = MISSING),
            OwnerCalendarEvents(listOf(WORK, HOME)), TestAlarms(SET, fillers = true), AlarmGrants(MISSING),
        ),
        // The alarms at the four reminder times must ring tomorrow: one set once while its time is still ahead today rings today.
        check = listOf(ClockAlarmsAt(SET + OTHER + MISSING, tomorrow = SET + MISSING)),
        dryRun = DryRun("meetings-alarms.json", setup = listOf(ShowFixtureEvent(WORK.events.first())), phoneScript = "meetings-alarms-a71.json"),
        rehearsal = Rehearsal.Steps(listOf(ReadFixtureReminders(WORK), TestAlarms(MISSING))),
        ownerData = false,
    )

    val ALL = listOf(MEETINGS_ALARMS)
}
