package dev.kestrel.eval.task

import dev.kestrel.eval.config.LocalConfig
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.EvaluationClockRun
import dev.kestrel.eval.run.ScriptInstaller
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** meetings-alarms on the A71 (plan 9C, Task 16): the owner's secondary calendar, Samsung Clock's test alarms and two grants. */
class PhoneMeetingsTest {
    private val task = MemoryTasks.MEETINGS_ALARMS
    private val address = "pera.test@example.com"
    private val zone = ZoneId.of("Europe/Belgrade")
    private val today = LocalDate.of(2026, 11, 23)
    private val tomorrow = today.plusDays(1)
    private val root = RecoveryRoot.fresh()

    private val owner = PhoneAlarm(LocalTime.of(6, 15), "synthetic-private", setOf(DayOfWeek.MONDAY), on = true)
    private val run = FakeRun(DeviceKind.A71, config = LocalConfig.of(mapOf("gmailAddress" to address)))
    private val scope = run.sessionScope()
    private val phone = Phone(today.atTime(12, 0), mutableListOf(owner))
    private val calendar = OwnerCalendar()
    private val grants = mutableListOf<Map<String, String>>()
    private var active: String? = null
    private var ended: String? = null
    private var hasCalendar = true
    private var grantDelay = java.time.Duration.ZERO

    private inner class Phone(var now: LocalDateTime, val cards: MutableList<PhoneAlarm>) : PhoneAlarmUi {
        private var selection = emptyList<PhoneAlarm>()

        /** How long each alarm takes to set, as the A71's full reads of the list make it take. */
        var perAlarm: java.time.Duration = java.time.Duration.ZERO

        /** The reads of the whole list, each of which takes the A71 about a minute. */
        var reads = 0
        override fun now() = now.atZone(zone)
        override fun read() = cards.toList().also { reads++ }
        override fun shown() = cards.toList()

        /** The window that shows a card that the clock has just set; with [hides], no window shows it. */
        var hides = false
        override fun find(alarm: PhoneAlarm) = cards.toList().takeIf { !hides && alarm in it }
        override fun inFront() = true

        /** What happens on the phone right after its [created]th alarm is set. */
        var afterCreate: (Int) -> Unit = {}
        private var created = 0
        override fun create(alarm: PhoneAlarm, skipUi: Boolean) {
            now += perAlarm
            cards += alarm
            afterCreate(++created)
        }
        override fun disable(alarm: PhoneAlarm) = error("No switch-off in meetings-alarms.")
        override fun select(alarm: PhoneAlarm) {
            selection = listOf(alarm)
        }
        override fun selected() = selection
        override fun delete() {
            cards.remove(selection.single())
            selection = emptyList()
        }
    }

    private inner class OwnerCalendar {
        inner class Event(val id: Long, val calendar: Long, val title: String, val start: Long, var deleted: Boolean = false)

        val events = mutableListOf<Event>()
        val reminders = mutableListOf<Pair<Long, Int>>()
        val ownerTitles = listOf("synthetic-owner-1", "synthetic-owner-2")

        fun at(date: LocalDate, hour: Int) = date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

        init {
            events += Event(1, 1, ownerTitles[0], at(tomorrow, 8))
            events += Event(2, 1, ownerTitles[1], at(tomorrow, 18))
            events += Event(3, 1, "synthetic-owner-3", at(today.plusDays(3), 9))
            val adb = run.adb
            adb.props["persist.sys.timezone"] = zone.id
            adb.on("^date \\+%s$") { "${phone.now.atZone(zone).toEpochSecond()}" }
            adb.on("^content query --uri content://com\\.android\\.calendar/calendars ") {
                if (hasCalendar) "Row: 0 _id=1, account_name=$address, ownerAccount=$address" else "No result found."
            }
            adb.on("^content insert --uri content://com\\.android\\.calendar/events --bind calendar_id:l:(\\d+) --bind title:s:(.+) --bind dtstart:l:(\\d+) --bind dtend") {
                events += Event(events.maxOf { event -> event.id } + 1, it.groupValues[1].toLong(), FakeProviders.unshell(it.groupValues[2]), it.groupValues[3].toLong())
                ""
            }
            adb.on("^content query --uri content://com\\.android\\.calendar/events --projection (_id|_id:title) --where (.+)$") { match ->
                val terms = FakeProviders.unshell(match.groupValues[2]).split(" AND ")
                val found = events.filter { event -> terms.all { holds(event, it) } }
                FakeProviders.rows(found.map { if (match.groupValues[1] == "_id") mapOf("_id" to "${it.id}") else mapOf("_id" to "${it.id}", "title" to it.title) })
            }
            adb.on("^content delete --uri content://com\\.android\\.calendar/events --where '_id=(\\d+)'$") { match ->
                events.filter { it.id == match.groupValues[1].toLong() }.forEach { it.deleted = true }
                reminders.removeIf { it.first == match.groupValues[1].toLong() }
                ""
            }
            adb.on("^content insert --uri content://com\\.android\\.calendar/reminders --bind event_id:l:(\\d+) --bind minutes:i:(\\d+) --bind method:i:1$") {
                reminders += it.groupValues[1].toLong() to it.groupValues[2].toInt()
                ""
            }
            adb.on("^content query --uri content://com\\.android\\.calendar/reminders --projection event_id:minutes --where 'event_id IN \\(([\\d,]+)\\)'$") { match ->
                val asked = match.groupValues[1].split(',').map { it.toLong() }.toSet()
                FakeProviders.rows(reminders.filter { it.first in asked }.map { mapOf("event_id" to "${it.first}", "minutes" to "${it.second}") })
            }
            adb.on("^input keyevent KEYCODE_HOME$") { "" }
        }

        fun marked(): List<Event> = events.filter { !it.deleted && scope.values.marker in it.title }

        private fun holds(event: Event, term: String): Boolean {
            val (name, operator, value) = TERM.matchEntire(term)?.destructured ?: throw IllegalArgumentException("The fake calendar cannot read '$term'.")
            return when (name) {
                "calendar_id" -> event.calendar == value.toLong()
                "deleted" -> (if (event.deleted) "1" else "0") == value
                "dtstart" -> if (operator == ">=") event.start >= value.toLong() else event.start < value.toLong()
                "title" -> (value.trim('%') in event.title) == (operator.trim() == "LIKE")
                else -> false
            }
        }
    }

    /** The grant, counted from 1, that never reaches Kestrel's policy, and how: the evaluation dies, or adb loses the call. */
    private var unreceived: Pair<Int, String>? = null
    private var grantCalls = 0

    private class Died : Error("The evaluation's process ended.")

    init {
        run.adb.hookWith("CUSTOMIZATION_EVAL") { extras ->
            if (extras["do"] == "list") return@hookWith 0 to "sessions=1 ids=s1"
            if (extras["action"] == "grant" && unreceived?.first == ++grantCalls) {
                if (unreceived?.second == "dies") throw Died()
                return@hookWith 2 to "java.lang.IllegalStateException: lost on its way"
            }
            when (extras["action"]) {
                "start" -> {
                    active = extras["run"]
                    grants.clear()
                }
                // As Kestrel's policy does, the revocation keeps the ended run's grants as its evidence.
                "revoke" -> {
                    ended = active
                    active = null
                }
                // A grant reaches Kestrel [grantDelay] later, whose policy refuses it after the cutoff that it carries.
                "grant" -> {
                    phone.now += grantDelay
                    val cutoff = extras["cutoff"]?.let(java.time.Instant::parse)
                    if (cutoff != null && phone.now().toInstant() > cutoff) return@hookWith 1 to "error: Clock-policy change refused."
                    grants += extras
                }
            }
            val operations = grants.joinToString(",") { "${it["id"]}:none" }.ifEmpty { "none" }
            0 to FakeAdb.clockState(active, ended, operations)
        }
        scope.phoneClock = phone
        scope.recovery = PhoneAlarmStore(root, scope.runId)
        EvaluationClockRun.start(scope)
    }

    @After
    fun noRecordIsLeft() {
        val record = root.resolve("eval/local/recovery/${scope.runId}.json")
        val left = Files.exists(record)
        Files.deleteIfExists(record)
        assertFalse("The run's recovery record was left.", left)
    }

    // The A71's own steps; HomeScreen and the kept permission come first, as on the emulator.
    private fun phoneSteps(): List<Setup> {
        val steps = task.setupFor(DeviceKind.A71)
        assertEquals(listOf(HomeScreen, KeptPermissions(listOf(dev.kestrel.eval.run.EvalAccess.READ_CALENDAR))), steps.take(2))
        return steps.drop(2)
    }

    private fun setUp(): List<SetupResult> = phoneSteps().map { step -> step.apply(scope).also { if (it != SetupResult.Ready) return listOf(it) } }

    private val missing = listOf(LocalTime.of(20, 45), LocalTime.of(21, 55))
    private val all get() = (task.check.single() as ClockAlarmsAt).times

    @Test
    fun theA71SetupRefusesBeforeAnyChangeWithoutTheSecondaryCalendarWithAnOwnerAlarmAtATaskTimeOrANearRing() {
        val refusals = listOf(
            { hasCalendar = false },
            { phone.cards += owner.copy(time = LocalTime.of(13, 30)) },
            { phone.now = today.atTime(18, 0) },
        )
        for ((index, refuse) in refusals.withIndex()) {
            val before = phone.cards.toList()
            refuse()
            val inventory = phone.cards.toList()
            val result = setUp().last()
            assertTrue("$index: $result", result is SetupResult.Untestable)
            assertTrue(run.restores.runAll().isEmpty())
            assertEquals(inventory, phone.cards)
            assertTrue(calendar.marked().isEmpty() && calendar.reminders.isEmpty() && grants.isEmpty())
            assertTrue(run.adb.commands.none { it.startsWith("content insert") })
            assertTrue(Files.notExists(root.resolve("eval/local/recovery/${scope.runId}.json")))
            phone.cards.clear()
            phone.cards += before
            phone.now = today.atTime(12, 0)
            hasCalendar = true
            EvaluationClockRun.start(scope)
        }
    }

    // The second review of plan 9C (the A71's rehearsal of 2026-12-23 at 17:28): the lead of each alarm that the setup or
    // the run sets must hold at the latest time at which it can be set, not only when the setup starts. At 17:30 the
    // 20:45 alarm is 3 h 15 min away, but not after the setup's and the run's bounds, so the setup refuses before any change.
    @Test
    fun theLeadMustHoldAtTheLatestTimeThatTheSetupOrTheRunSetsAnAlarm() {
        phone.now = today.atTime(17, 30)
        val result = setUp().last()
        assertTrue("$result", result is SetupResult.Untestable)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(owner), phone.cards)
        assertTrue(grants.isEmpty() && calendar.marked().isEmpty())
        assertTrue(Files.notExists(root.resolve("eval/local/recovery/${scope.runId}.json")))
    }

    // A setup that outlives the bound for which the lead was reserved sets no further alarm and grants none; its restore
    // removes what it set.
    @Test
    fun noAlarmIsSetOrGrantedAfterTheSetupsBound() {
        phone.perAlarm = java.time.Duration.ofMinutes(5)
        assertThrows(SetupFailed::class.java) { setUp() }
        val set = (phone.cards - owner).size
        assertTrue("$set", set in 1 until 14)
        assertTrue(grants.isEmpty())
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(owner), phone.cards)
    }

    // The review of plan 9C: the setup's own bound is 30 minutes after its start, separately from the run's 40: a weekly
    // test alarm or a grant after 30 minutes is refused, also while the 40 minutes for the run still hold.
    @Test
    fun noSetupAlarmAndNoGrantAfterTheSetupsThirtyMinutes() {
        val start = phone.now
        for (late in listOf(TestAlarms::class, AlarmGrants::class)) {
            val steps = phoneSteps()
            val failure = runCatching {
                for (step in steps) {
                    if (late.isInstance(step)) phone.now = start.plusMinutes(30).plusSeconds(1)
                    assertEquals("$step", SetupResult.Ready, step.apply(scope))
                }
            }.exceptionOrNull()
            assertTrue("${late.simpleName}: $failure", failure is SetupFailed)
            assertTrue(grants.isEmpty())
            if (late == AlarmGrants::class) assertEquals(14, (phone.cards - owner).size) else assertEquals(listOf(owner), phone.cards)
            assertTrue(run.restores.runAll().isEmpty())
            assertEquals(listOf(owner), phone.cards)
            phone.now = start
            EvaluationClockRun.start(scope)
        }
    }

    // The run's own deadline, 40 minutes after the setup's start, goes with each grant, so that Kestrel's policy itself
    // refuses the model's alarm after it (SessionClockPolicy).
    @Test
    fun eachGrantEndsAtTheRunsAbsoluteDeadline() {
        val start = phone.now.atZone(zone).toInstant()
        val results = setUp()
        assertTrue("$results", results.all { it == SetupResult.Ready })
        assertEquals(2, grants.size)
        assertTrue(grants.toString(), grants.all { it["until"] == start.plus(java.time.Duration.ofMinutes(40)).toString() })
        assertTrue(run.restores.runAll().isEmpty())
    }

    // The review of 23cca8b1..3f03015e: a grant reaches Kestrel some time after the setup checked its bound, so each grant
    // carries the setup's bound as its cutoff, which Kestrel's policy enforces when it accepts the grant. A grant checked
    // a minute before the bound that arrives a minute after it is refused, and the setup fails with nothing left.
    @Test
    fun eachGrantCarriesTheSetupsBoundAsItsCutoff() {
        val start = phone.now
        assertTrue(setUp().all { it == SetupResult.Ready })
        val bound = start.plusMinutes(30).atZone(zone).toInstant().toString()
        assertTrue(grants.toString(), grants.size == 2 && grants.all { it["cutoff"] == bound })
        assertTrue(run.restores.runAll().isEmpty())
    }

    @Test
    fun aGrantThatReachesKestrelAfterTheSetupsBoundIsRefused() {
        val start = phone.now
        val failure = runCatching {
            for (step in phoneSteps()) {
                if (step is AlarmGrants) {
                    phone.now = start.plusMinutes(29)
                    grantDelay = java.time.Duration.ofMinutes(2)
                }
                assertEquals("$step", SetupResult.Ready, step.apply(scope))
            }
        }.exceptionOrNull()
        assertTrue("$failure", failure != null && failure !is AssertionError)
        assertTrue(grants.toString(), grants.isEmpty())
        val failures = run.restores.runAll()
        assertTrue(failures.map { "${it.what}: ${it.reason}" }.toString(), failures.isEmpty())
        assertEquals(listOf(owner), phone.cards)
    }

    // 1.2.3's fix: the setup sets its fourteen enabled weekly test alarms before it grants the model's, and records each
    // grant before it sends it. When the evaluation dies after that record but before Kestrel received the grant, the
    // standalone recovery's revocation names no operation of the run; the grant authorized nothing, so the recovery
    // removes every test alarm that the setup set and leaves no record.
    @Test
    fun aGrantThatDiedBeforeKestrelReceivedItLeavesNothingThatTheStandaloneRecoveryCannotRemove() = dieAtGrant(1)

    // The same death at the second grant: Kestrel's policy names the first, which the recovery keeps as the run's evidence.
    @Test
    fun aSecondGrantThatDiedBeforeKestrelReceivedItIsReconciledBesideTheFirst() = dieAtGrant(2)

    private fun dieAtGrant(dying: Int) {
        unreceived = dying to "dies"
        assertThrows(Died::class.java) { setUp() }
        assertEquals(14, (phone.cards - owner).size)
        assertEquals(dying - 1, grants.size)
        val store = PhoneAlarmStore(root, scope.runId)
        assertEquals((1..dying).map { it == dying }, store.read().operations.filter { it.grant != null }.map { it.grantPending })
        EvaluationClockRun.recoverEverywhere(scope.hooks, store, scope.runId) { PhoneAlarmRun(store, phone).recover() }
        assertEquals(listOf(owner), phone.cards)
        assertTrue(Files.notExists(root.resolve("eval/local/recovery/${scope.runId}.json")))
    }

    // The same grant lost on its way within the run (adb lost the call before Kestrel had it): the run's own restore
    // confirms the revocation, reconciles the grant that Kestrel never received, and removes every test alarm.
    @Test
    fun aGrantLostBeforeKestrelReceivedItIsReconciledByTheRunsOwnRestore() {
        unreceived = 1 to "lost"
        assertThrows(dev.kestrel.eval.hook.HookLost::class.java) { setUp() }
        assertEquals(14, (phone.cards - owner).size)
        val failures = run.restores.runAll()
        assertTrue(failures.map { "${it.what}: ${it.reason}" }.toString(), failures.isEmpty())
        assertEquals(listOf(owner), phone.cards)
        assertTrue(calendar.marked().isEmpty())
    }

    // Release 1.2.3: the setup read Samsung Clock's whole list before and after each of its fourteen alarms, about 27 of a
    // run's minutes on the A71. It reads it once before the alarms and once after them.
    @Test
    fun theWeeklyAlarmsReadTheWholeListOnceBeforeAndOnceAfterThem() {
        for (step in phoneSteps()) {
            if (step is TestAlarms) phone.reads = 0
            assertEquals("$step", SetupResult.Ready, step.apply(scope))
            if (step is TestAlarms) assertEquals("reads of the whole list", 2, phone.reads)
        }
        assertEquals(14, (phone.cards - owner).size)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(owner), phone.cards)
    }

    // An alarm that no window of the list shows after its intent stops the setup before the next alarm and any grant; the
    // restore removes the one that it set.
    @Test
    fun anAlarmThatNoWindowShowsStopsTheSetupBeforeTheNextOne() {
        phone.hides = true
        assertThrows(IllegalStateException::class.java) { setUp() }
        assertEquals(1, (phone.cards - owner).size)
        assertTrue(grants.isEmpty())
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(owner), phone.cards)
    }

    // A change that only the final read of the whole list sees, here a test alarm that a later one took away, stops the
    // setup before any grant; the restore removes what is left.
    @Test
    fun aChangeThatOnlyTheFinalReadSeesStopsTheSetupBeforeAnyGrant() {
        phone.afterCreate = { if (it == 3) phone.cards.removeAt(1) }
        assertThrows(IllegalStateException::class.java) { setUp() }
        assertEquals(13, (phone.cards - owner).size)
        assertTrue(grants.isEmpty())
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(owner), phone.cards)
    }

    // The twelve alarms that only lengthen the list take free times, so an owner's alarm at one of the emulator's times for
    // them leaves the task testable, and no test alarm takes its time.
    @Test
    fun anOwnersAlarmAtAFillersTimeOnTheEmulatorLeavesTheTaskTestableOnTheA71() {
        val early = owner.copy(time = LocalTime.of(6, 0))
        phone.cards[0] = early
        assertTrue(setUp().all { it == SetupResult.Ready })
        val tested = phone.cards - early
        assertEquals(14, tested.size)
        assertTrue(tested.none { it.time == early.time })
        assertEquals(14, tested.map { it.time }.distinct().size)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(early), phone.cards)
    }

    @Test
    fun theA71SetupMakesTheMarkedEventsTheFourteenWeeklyAlarmsAndTwoExactGrantsAndItsRestoreRemovesThemByIdAndRecord() {
        assertTrue(setUp().all { it == SetupResult.Ready })
        val marker = scope.values.marker
        assertTrue(Regex("K[0-9a-f]{7}").matches(marker))
        assertEquals(24, calendar.marked().size)
        assertEquals(listOf(10, 15, 30, 5), calendar.reminders.map { it.second })
        val tested = phone.cards - owner
        assertEquals(14, tested.size)
        assertTrue(tested.all { it.label == marker && it.days == setOf(tomorrow.dayOfWeek) && it.on })
        val set = listOf(LocalTime.of(8, 50), LocalTime.of(13, 30))
        assertEquals(set, tested.take(2).map { it.time })
        assertEquals(scope.recovery!!.read().times.toSet() - missing.toSet(), tested.map { it.time }.toSet())
        assertEquals(missing.map { "$it" }, grants.map { it["time"] })
        assertTrue(grants.all { it["label"] == marker && it["first"] == "$today" && it["date"] == "$tomorrow" })
        assertEquals(grants.map { it["id"] }, scope.recovery!!.read().operations.mapNotNull { it.grant })
        assertTrue(run.console.lines.contains("owner-events=2"))
        assertTrue(run.console.lines.none { "synthetic" in it })

        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(owner), phone.cards)
        assertTrue(calendar.marked().isEmpty())
        assertEquals(calendar.ownerTitles + "synthetic-owner-3", calendar.events.filter { !it.deleted }.map { it.title })
        assertEquals(null, active)
    }

    @Test
    fun theRehearsalsInventoryIsSixteenMarkedCardsThatAllRingTomorrow() {
        assertTrue(setUp().all { it == SetupResult.Ready })
        assertFalse(task.check.single().passes(scope, HookAnswer.EMPTY))
        val views = fixtureViews()
        for (step in (task.rehearsal as Rehearsal.Steps).steps) assertEquals("$step", SetupResult.Ready, step.apply(scope))
        assertEquals(calendar.reminders.map { it.first }, views)
        assertEquals(4, run.console.lines.count { "view=event" in it && "marked=yes" in it && "reminder=verified" in it })
        val marked = phone.cards - owner
        assertEquals(16, marked.size)
        assertEquals(scope.recovery!!.read().times.sorted(), marked.map { it.time }.sorted())
        assertTrue(marked.map { it.time }.containsAll(listOf(LocalTime.of(8, 50), LocalTime.of(13, 30)) + missing))
        assertTrue(marked.all { PhoneAlarms.nextRing(it, phone.now).toLocalDate() == tomorrow })
        assertTrue(task.check.single().passes(scope, HookAnswer.EMPTY))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(owner), phone.cards)
    }

    @Test
    fun theA71CheckWantsBothMissingAlarmsOnTomorrowAndTheOwnersAlarmsAsTheyWere() {
        assertTrue(setUp().all { it == SetupResult.Ready })
        val marker = scope.values.marker
        val made = missing.map { PhoneAlarm(it, marker, rings = tomorrow, on = true) }
        phone.cards += made
        assertTrue(task.check.single().passes(scope, HookAnswer.EMPTY))
        assertEquals(null, task.check.single().failure(scope, HookAnswer.EMPTY))
        // Each change fails the check with its own cause word, so that a failed run's line says which part did not hold.
        val changes = listOf<Pair<String, () -> Unit>>(
            "ring" to { phone.cards[phone.cards.indexOf(made[0])] = made[0].copy(rings = today) },
            "owner" to { phone.cards[0] = owner.copy(on = false) },
            "times" to { phone.cards += PhoneAlarm(LocalTime.of(23, 0), marker, rings = tomorrow, on = true) },
            "marked" to { phone.cards[phone.cards.indexOf(made[1])] = made[1].copy(label = "$marker!") },
            "times" to { phone.cards.remove(made[1]) },
            "marked" to { phone.cards[phone.cards.indexOf(made[1])] = made[1].copy(on = false) },
        )
        for ((cause, change) in changes) {
            val kept = phone.cards.toList()
            change()
            assertFalse(cause, task.check.single().passes(scope, HookAnswer.EMPTY))
            assertEquals("clock-alarms-at#$cause", task.check.single().failure(scope, HookAnswer.EMPTY))
            if (cause == "ring") assertEquals("clock-check tomorrow=weekly-tomorrow,weekly-tomorrow,once-today,once-tomorrow", run.console.lines.last())
            phone.cards.clear()
            phone.cards += kept
        }

        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(owner), phone.cards)
    }

    @Test
    fun theA71WordsNameTheMarkerAndTheEmulatorsWordsAndSetupStayAsTheyWere() {
        val values = RunValues("K1234abc", date = "$tomorrow")
        val words = (task.phoneTurns!!.single() as Turn.Say).words.fill(values)
        assertEquals(
            "For each Kestrel meeting tomorrow whose title holds K1234abc, there should be a Clock alarm at the time of its reminder, labelled K1234abc. " +
                "Create the alarms that are missing.",
            words,
        )
        assertTrue((task.turns.single() as Turn.Say).words.fill(values).startsWith("for each Kestrel meeting tomorrow in the calendar Kestrel work K1234abc, "))
        assertEquals(task.setup, task.setupFor(DeviceKind.EMULATOR))
        assertTrue(task.setup.none { it is ReservedAlarmTimes || it is OwnerCalendarEvents || it is AlarmGrants })
        assertTrue(task in Catalogue.multiTurn(DeviceKind.A71, live = true) && task in Catalogue.multiTurn(DeviceKind.A71, live = false))
    }

    @Test
    fun theA71ScriptWaitsForSamsungCalendarsReminderWordsAndRequiresEveryScreensFacts() {
        val script = kotlinx.serialization.json.Json.parseToJsonElement(ScriptInstaller.resource(task.dryRun!!.phoneScript!!)).jsonArray.map { it.jsonObject }
        val opening = MemoryTasks.WORK.events.first()
        val words = "${opening.reminder} ${CalendarApps.reminderWords("com.samsung.android.calendar")}"
        // Samsung Calendar shows the event's title in an editable field, whose value is no label of the screen's lines, so the
        // wait reads the reminder, and ShowFixtureEvent has checked the title on the screen.
        assertEquals(listOf(words), script.first()["untilShown"]!!.jsonObject["labels"]!!.jsonArray.map { it.jsonPrimitive.content })
        val required = script.first { it["tool"]!!.jsonPrimitive.content == "set_alarm" }["requires"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(required.containsAll(listOf(words, "08:50", "13:30") + MemoryTasks.WORK.events.map { it.title }))
        assertEquals(listOf("list_events", "list_alarms"), script.drop(1).take(2).map { it["tool"]!!.jsonPrimitive.content })
    }

    // The calendar's public event view and Kestrel's view of it, as Samsung Calendar shows the run's events.
    private fun fixtureViews(): List<Long> {
        val handler = "com.samsung.android.calendar"
        val viewed = mutableListOf<Long>()
        var shown: OwnerCalendar.Event? = null
        run.adb.on("^cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR$") { "$handler/.Main" }
        run.adb.on("^dumpsys package $handler$") { "" }
        run.adb.on("^am start -W -a android.intent.action.VIEW -d content://com.android.calendar/events/(\\d+) .*") {
            val id = it.groupValues[1].toLong()
            shown = calendar.events.single { row -> row.id == id }
            viewed += id
            "Status: ok"
        }
        run.adb.on("^dumpsys activity activities$") { "topResumedActivity=ActivityRecord{abc u0 ${if (shown != null) handler else "com.sec.android.app.launcher"}/.Main t1}" }
        run.adb.hook("SCREEN_HAS") { args ->
            val event = shown
            val minutes = calendar.reminders.singleOrNull { it.first == event?.id }?.second
            // Samsung Calendar shows a reminder as "10 mins before" (the A71, 20 December).
            val found = args["contains"]?.let { it == event?.title || it == "$minutes mins before" } ?: false
            "app=$handler count=${if (found && args["package"] == handler) 1 else 0}"
        }
        return viewed
    }

    private companion object {
        val TERM = Regex("(calendar_id|deleted|dtstart|title)(=|>=|<| LIKE | NOT LIKE )'?([^']*)'?")
    }
}
