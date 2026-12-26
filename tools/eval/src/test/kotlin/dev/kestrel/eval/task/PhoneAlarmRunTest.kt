package dev.kestrel.eval.task

import dev.kestrel.eval.command.AlarmAction
import dev.kestrel.eval.command.ClockAlarmsCommand
import dev.kestrel.eval.command.Command
import dev.kestrel.eval.command.Environment
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.Processes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class PhoneAlarmRunTest {
    private val now = LocalDateTime.of(2031, 2, 3, 9, 0)
    private val run = "unit-${UUID.randomUUID()}"
    private val checkout = Path.of("").toAbsolutePath().parent.parent
    private val root = RecoveryRoot.fresh()
    private val path = root.resolve("eval/local/recovery/$run.json")
    private val store = PhoneAlarmStore(root, run)
    private val owner = PhoneAlarm(LocalTime.NOON, "synthetic-private", rings = now.toLocalDate(), on = false)
    private val record = PhoneAlarms.reserve(run, listOf(owner), 1, now.atZone(BELGRADE))
    private val alarm = owner.copy(time = record.times.single(), label = record.marker, on = true)
    private val cards = mutableListOf(owner)
    private val states = mutableListOf<AlarmState>()
    private var current = now
    private var perRead = java.time.Duration.ZERO
    private var complete = true
    private var selected = listOf(alarm)
    private var front = true
    private var takesExisting = false
    private var reads = 0
    private var deletes = true
    private val clock = object : PhoneAlarmUi {
        override fun now() = current.atZone(BELGRADE)
        override fun read(): List<PhoneAlarm>? {
            reads++
            current += perRead
            return if (complete) cards.toList() else null
        }
        override fun shown(): List<PhoneAlarm>? = if (complete) cards.toList() else null
        override fun find(alarm: PhoneAlarm): List<PhoneAlarm>? = if (complete) cards.toList() else null
        override fun inFront() = front
        override fun create(alarm: PhoneAlarm, skipUi: Boolean) {
            states += store.read().operations.last().state
            if (takesExisting) cards[1] = cards[1].copy(on = true) else cards += alarm
        }
        override fun select(alarm: PhoneAlarm) {
            states += store.read().operations.last().state
        }
        override fun disable(alarm: PhoneAlarm) {
            states += store.read().operations.last().state
            cards[cards.indexOf(alarm)] = alarm.copy(on = false)
        }
        override fun selected() = selected
        override fun delete() {
            states += store.read().operations.last().state
            if (deletes) cards.remove(selected.single())
        }
    }
    private val session = PhoneAlarmRun(store, clock)

    // Release 1.2.3: the recovery read the whole list after each removal, 16 times for meetings-alarms on the A71. It reads
    // it once before the removals and once after them, and confirms each removal where the list shows it.
    @Test fun recoveryReadsTheWholeListOnceBeforeAndOnceAfterItsRemovals() {
        val three = PhoneAlarms.reserve(run, listOf(owner), 3, now.atZone(BELGRADE))
        val alarms = three.times.mapIndexed { index, time -> owner.copy(time = time, label = three.marker + "ABC"[index], on = true) }
        try {
            store.create(three.copy(operations = alarms.map { PhoneOperation(it, AlarmState.CREATED) }))
            cards += alarms
            val deleted = mutableListOf<PhoneAlarm>()
            val recovery = PhoneAlarmRun(
                store,
                object : PhoneAlarmUi by clock {
                    override fun select(alarm: PhoneAlarm) {
                        selected = listOf(alarm)
                    }
                    override fun delete() {
                        deleted += selected.single()
                        cards.remove(selected.single())
                    }
                },
            )
            reads = 0
            recovery.recover()
            assertEquals(2, reads)
            assertEquals(alarms.reversed(), deleted)
            assertEquals(listOf(owner), cards)
            assertTrue(Files.notExists(path))
        } finally {
            Files.deleteIfExists(path)
        }
    }

    // A deletion that the list still shows stops the recovery before the next one, and the record stays.
    @Test fun aRemovalThatTheListStillShowsStopsTheRecovery() = withRecord {
        session.create(alarm, true, null)
        deletes = false
        assertThrows(IllegalStateException::class.java) { session.recover() }
        assertEquals(AlarmState.DELETING, store.read().operations.single().state)
        assertTrue(Files.exists(path))
    }

    // An owner's card that a removal took with it is found by the final read of the whole list, and the record stays.
    @Test fun anOwnersCardLostAtARemovalFailsTheFinalComparison() = withRecord {
        session.create(alarm, true, null)
        val recovery = PhoneAlarmRun(
            store,
            object : PhoneAlarmUi by clock {
                override fun delete() {
                    cards.clear()
                }
            },
        )
        assertThrows(IllegalStateException::class.java) { recovery.recover() }
        assertTrue(Files.exists(path))
    }

    @Test fun thePhonePromptAndSingleGrantAgreeWithTheDurablePlanBeforeAnIntent() {
        val fixture = FakeRun(dev.kestrel.eval.device.DeviceKind.A71)
        val scope = fixture.sessionScope()
        scope.phoneClock = clock
        scope.recovery = PhoneAlarmStore(root, scope.runId)
        var grants = 0
        var granted = "none"
        fixture.adb.hook("CUSTOMIZATION_EVAL") { extras ->
            if (extras["action"] == "grant") {
                grants++
                granted = "${extras["id"]}:none"
                val op = scope.recovery!!.read().operations.single()
                assertEquals(op.alarm.label, extras["label"])
                assertEquals(op.alarm.time.toString(), extras["time"])
                assertEquals(now.toLocalDate().toString(), extras["first"])
                assertEquals(op.destination!!.rings.toString(), extras["date"])
                assertTrue(op.alarm.time >= now.toLocalTime().plusHours(3))
            }
            if (extras["action"] == "revoke") FakeAdb.clockState(null, scope.runId, granted) else FakeAdb.clockState(scope.runId, operations = granted)
        }
        fixture.adb.on("^input keyevent KEYCODE_HOME$") { "" }
        try {
            dev.kestrel.eval.run.EvaluationClockRun.start(scope)
            assertEquals(SetupResult.Ready, AlarmSetup(1).apply(scope))
            val prompt = (ClockTasks.ALARM.phoneTurns!!.single() as Turn.Say).words.fill(scope.values)
            assertTrue(scope.values.marker in prompt && scope.values.time!! in prompt && "tomorrow" in prompt)
            assertEquals(1, grants)
            assertTrue(fixture.restores.runAll().isEmpty())
        } finally {
            Files.deleteIfExists(root.resolve("eval/local/recovery/${scope.runId}.json"))
        }
    }

    // The review of round 5: an alarm or alarm-date grant must reach Kestrel within one hook call of the moment that the
    // setup issues it, after its recovery record is written, so its cutoff counts the time that the A71 took since the
    // setup read its time. On an A71 whose every read takes 20 s, a grant that takes 45 s to reach Kestrel is accepted;
    // one that takes longer than the hook's own time limit is still refused, and the setup fails with nothing left.
    @Test fun aGrantsCutoffCountsFromItsIssueToTheHook() {
        for ((transit, accepted) in listOf(45L to true, 62L to false)) {
            val fixture = FakeRun(DeviceKind.A71)
            val scope = fixture.sessionScope()
            fun pass(seconds: Long) {
                current = current.plusSeconds(seconds)
                fixture.clock.time += seconds.seconds
            }
            scope.phoneClock = object : PhoneAlarmUi by clock {
                override fun now() = clock.now().also { pass(20) }
            }
            scope.recovery = PhoneAlarmStore(root, scope.runId)
            var granted = "none"
            fixture.adb.hookWith("CUSTOMIZATION_EVAL") { extras ->
                if (extras["action"] == "grant") {
                    pass(transit)
                    if (current.atZone(BELGRADE).toInstant() > java.time.Instant.parse(extras["cutoff"])) return@hookWith 1 to "error: Clock-policy change refused."
                    granted = "${extras["id"]}:none"
                }
                0 to if (extras["action"] == "revoke") FakeAdb.clockState(null, scope.runId, granted) else FakeAdb.clockState(scope.runId, operations = granted)
            }
            fixture.adb.on("^input keyevent KEYCODE_HOME$") { "" }
            try {
                dev.kestrel.eval.run.EvaluationClockRun.start(scope)
                val result = runCatching { AlarmSetup(1).apply(scope) }
                assertEquals("$transit s: $result", accepted, result.getOrNull() == SetupResult.Ready)
                if (!accepted) assertTrue("$result", result.exceptionOrNull() is SetupFailed)
                assertEquals("$transit s", accepted, granted != "none")
                assertTrue(fixture.restores.runAll().isEmpty())
                assertEquals(listOf(owner), cards)
            } finally {
                Files.deleteIfExists(root.resolve("eval/local/recovery/${scope.runId}.json"))
                current = now
            }
        }
    }

    @Test fun standaloneRecoveryOfTwoWeeklyAlarmsAndADecoyNeverRecordsFixtures() {
        val fixture = FakeRun(DeviceKind.A71)
        val environment = Environment(checkout, { fixture.adb }, Processes { _, _ -> error("Unexpected process") }, fixture.clock, System.out, {})
        val command = Command.ClockAlarms(fixture.adb.serial, AlarmAction.Recover(run))
        val reader = ClockAlarmsCommand(environment, command).clock
        val decoy = if (record.marker == "K0000000") "K1111111" else "K0000000"
        val alarms = List(3) { index ->
            PhoneAlarm(LocalTime.of(14 + index, 0), if (index == 2) decoy else record.marker, setOf(java.time.DayOfWeek.of(index + 1)), on = true)
        }
        val interrupted = record.copy(
            times = alarms.map { it.time }, decoy = decoy,
            operations = alarms.map { PhoneOperation(it, AlarmState.CREATING) },
        )
        val recovery = object : PhoneAlarmUi by clock {
            override fun recordRecovery(record: PhoneAlarmRecord) = reader.recordRecovery(record)
            override fun read(): List<PhoneAlarm> {
                assertEquals(listOf("-Serial", fixture.adb.serial, "-ClockReader", ProcessHandle.current().pid().toString()), reader.screenArguments())
                return cards.toList()
            }
            override fun select(alarm: PhoneAlarm) { selected = listOf(alarm) }
        }
        try {
            store.create(interrupted)
            cards += alarms
            PhoneAlarmRun(store, recovery).recover()
            assertEquals(listOf(owner), cards)
        } finally {
            Files.deleteIfExists(path)
        }
    }

    @Test fun longProbeRecoveryRequiresTheExactSentLabelAndAllOtherFields() = withRecord {
        val sent = alarm.copy(label = record.marker + "12345678901234567")
        session.create(sent, true, null, interrupt = true)
        assertEquals(sent, store.read().operations.single().alarm)
        cards[1] = sent.copy(label = sent.label.take(20))
        assertThrows(IllegalStateException::class.java) { session.recover() }
        cards[1] = sent.copy(label = sent.label.dropLast(1) + "X")
        assertThrows(IllegalStateException::class.java) { session.recover() }
        cards[1] = sent.copy(time = owner.time)
        assertThrows(IllegalStateException::class.java) { session.recover() }
        assertEquals(listOf(AlarmState.CREATING), states)
        cards[1] = sent
        selected = listOf(sent)
        session.recover()
        assertEquals(listOf(owner), cards)
        assertTrue(Files.notExists(path))
    }

    @Test fun aProbeCanDistinguishReactivationFromCreation() = withRecord {
        session.create(alarm, false, null)
        session.disable(alarm)
        takesExisting = true
        assertTrue(session.probe(alarm, true))
        assertEquals(inventoryWith(alarm), cards)
        session.recover()
        assertEquals(listOf(owner), cards)
    }

    private fun inventoryWith(test: PhoneAlarm) = listOf(owner, test)

    @Test fun anInterruptedDateMoveAcceptsOnlyTheOriginalOrAuthorizedFinalDate() = withRecord {
        session.create(alarm, true, null)
        val dated = alarm.copy(rings = now.toLocalDate().plusDays(7))
        assertThrows(IllegalStateException::class.java) {
            session.move(alarm, dated) {
                cards[1] = dated.copy(rings = dated.rings!!.plusDays(1))
                error("Interrupted")
            }
        }
        assertThrows(IllegalStateException::class.java) { session.recover() }
        cards[1] = dated
        selected = listOf(dated)
        session.recover()
        assertEquals(listOf(owner), cards)
    }

    @Test fun statesAreDurableBeforeEachAction() = withRecord {
        session.create(alarm, true, null)
        assertEquals(AlarmState.CREATED, store.read().operations.single().state)
        session.recover()
        assertEquals(listOf(AlarmState.CREATING, AlarmState.SELECTING, AlarmState.DELETING), states)
        assertEquals(listOf(owner), cards)
        assertTrue(Files.notExists(path))
    }

    @Test fun anIncompleteReadStopsBeforeAnyAction() = withRecord {
        complete = false
        assertThrows(IllegalStateException::class.java) { session.create(alarm, true, null) }
        assertTrue(states.isEmpty())
    }

    @Test fun leadTimeIsCheckedAgainAfterReservation() = withRecord {
        current = now.plusHours(2)
        assertThrows(IllegalArgumentException::class.java) { session.create(alarm, true, null) }
        assertTrue(states.isEmpty())
    }

    // The review of plan 9C: a read of the whole list can take minutes on the A71, so the setup's bound is checked against
    // the same fresh time as the lead, after the read, right before the alarm is set.
    @Test fun aReadThatCarriesTheCreationPastItsBoundSetsNothing() = withRecord {
        val bound = now.atZone(BELGRADE).toInstant().plusSeconds(60)
        perRead = java.time.Duration.ofMinutes(2)
        assertThrows(SetupFailed::class.java) { session.create(alarm, true, bound) }
        assertTrue(states.isEmpty())
        assertEquals(listOf(owner), cards)
        perRead = java.time.Duration.ZERO
        current = now
        store.write(record)
        session.create(alarm, true, bound.minusSeconds(60))
        assertEquals(inventoryWith(alarm), cards)
        session.recover()
    }

    @Test fun neitherAnUnmarkedAdditionNorAnOwnerChangeIsDeleted() = withRecord {
        session.create(alarm, true, null)
        cards += alarm.copy(label = "other")
        assertThrows(IllegalStateException::class.java) { session.recover() }
        cards.removeAt(cards.lastIndex)
        cards[0] = owner.copy(on = true)
        assertThrows(IllegalStateException::class.java) { session.recover() }
        assertEquals(listOf(AlarmState.CREATING), states)
        assertTrue(Files.exists(path))
    }

    @Test fun refusesTheWrongCardOrMultipleCardsOrAnotherApp() = withRecord {
        session.create(alarm, true, null)
        for (selection in listOf(listOf(owner), listOf(owner, alarm), emptyList())) {
            selected = selection
            assertThrows(IllegalStateException::class.java) { session.recover() }
        }
        selected = listOf(alarm)
        front = false
        assertThrows(IllegalStateException::class.java) { session.recover() }
        assertTrue(AlarmState.DELETING !in states)
        assertTrue(Files.exists(path))
    }

    @Test fun interruptedCreationWithNoNewCardNeedsNoDeletion() = withRecord {
        store.write(record.copy(operations = listOf(PhoneOperation(alarm, AlarmState.CREATING))))
        session.recover()
        assertTrue(states.isEmpty())
        assertTrue(Files.notExists(path))
    }

    @Test fun recoveryReconcilesTheRealCardAfterEachInterruption() {
        for (state in listOf(AlarmState.CREATING, AlarmState.SELECTING, AlarmState.DELETING)) {
            withRecord {
                store.write(record.copy(operations = listOf(PhoneOperation(alarm, state))))
                cards += alarm
                session.recover()
                assertEquals(listOf(owner), cards)
                assertTrue(Files.notExists(path))
            }
        }
    }

    @Test fun recoveryDoesNotDeleteACardFromAPlanThatWasNeverSent() = withRecord {
        store.write(record.copy(operations = listOf(PhoneOperation(alarm, AlarmState.PLANNED))))
        cards += alarm
        assertThrows(IllegalStateException::class.java) { session.recover() }
        assertTrue(states.isEmpty())
    }

    // Plan 9C, Task 16: meetings-alarms' weekly test alarms ring tomorrow, also at a time an hour ahead today, and they are
    // created while an authorization that the model has not used yet is recorded, whose card is not there.
    @Test fun aWeeklyAlarmOnTomorrowsDayIsCreatedBesideAnUnusedAuthorization() {
        val tomorrow = now.toLocalDate().plusDays(1)
        val near = now.toLocalTime().plusHours(1)
        val reserved = PhoneAlarms.reserve(run, listOf(owner), 2, now.atZone(BELGRADE), fixed = listOf(near), ring = { tomorrow.atTime(it) })
        val granted = PhoneAlarm(reserved.times[1], reserved.marker, rings = now.toLocalDate(), on = true)
        val weekly = PhoneAlarm(near, reserved.marker, setOf(tomorrow.dayOfWeek), on = true)
        try {
            store.create(reserved.copy(operations = listOf(PhoneOperation(granted, AlarmState.CREATING, granted.copy(rings = tomorrow), grant = "g1"))))
            session.create(weekly, true, null)
            assertEquals(listOf(owner, weekly), cards)
            assertEquals(listOf(AlarmState.CREATING, AlarmState.CREATED), store.read().operations.map { it.state })
            selected = listOf(weekly)
            session.recover()
            assertEquals(listOf(owner), cards)
            assertTrue(Files.notExists(path))
        } finally {
            Files.deleteIfExists(path)
        }
    }

    // Review of plan 9C: the owner's card on a later date is read again after the clock passed two midnights; it is still
    // his unchanged card, so the recovery removes the run's alarm and deletes the record.
    @Test fun recoveryTwoDaysLaterKeepsTheOwnersDatedCard() {
        fun ownerCard(day: java.time.LocalDate): PhoneAlarm {
            val spoken = if (day == now.toLocalDate()) "Thursday, 6 February" else "Tomorrow, 6 February"
            val xml = SamsungListXml.dated(spoken, "Thu, 6 Feb", name = "synthetic-private", time = "12:00")
            return PhoneAlarmPage.read(dev.kestrel.eval.device.UiDump.parse(xml), day)!!.cards.single()
        }
        val dated = ownerCard(now.toLocalDate())
        val reserved = PhoneAlarms.reserve(run, listOf(dated), 1, now.atZone(BELGRADE))
        val test = PhoneAlarm(reserved.times.single(), reserved.marker, rings = PhoneAlarms.firstRing(reserved.times.single(), now.atZone(BELGRADE)), on = true)
        val reading = object : PhoneAlarmUi by clock {
            override fun read() = listOf(ownerCard(current.toLocalDate())) + cards.drop(1)
        }
        try {
            store.create(reserved)
            cards[0] = dated
            PhoneAlarmRun(store, reading).create(test, true, null)
            current = now.plusDays(2)
            selected = listOf(test)
            PhoneAlarmRun(store, reading).recover()
            assertEquals(listOf(dated), cards)
            assertTrue(Files.notExists(path))
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun withRecord(test: () -> Unit) {
        try {
            store.create(record)
            test()
        } finally {
            Files.deleteIfExists(path)
        }
    }
}
