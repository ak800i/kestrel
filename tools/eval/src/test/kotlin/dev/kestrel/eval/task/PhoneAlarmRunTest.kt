package dev.kestrel.eval.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

class PhoneAlarmRunTest {
    private val now = LocalDateTime.of(2031, 2, 3, 9, 0)
    private val run = "unit-${UUID.randomUUID()}"
    private val root = Path.of("").toAbsolutePath().parent.parent
    private val path = root.resolve("eval/local/recovery/$run.json")
    private val store = PhoneAlarmStore(root, run)
    private val owner = PhoneAlarm(LocalTime.NOON, "synthetic-private", rings = now.toLocalDate(), on = false)
    private val record = PhoneAlarms.reserve(run, listOf(owner), 1, now)
    private val alarm = owner.copy(time = record.times.single(), label = record.marker, on = true)
    private val cards = mutableListOf(owner)
    private val states = mutableListOf<AlarmState>()
    private var current = now
    private var complete = true
    private var selected = listOf(alarm)
    private var front = true
    private val clock = object : PhoneAlarmUi {
        override fun now() = current
        override fun read() = if (complete) cards.toList() else null
        override fun inFront() = front
        override fun create(alarm: PhoneAlarm, skipUi: Boolean, sentLabel: String) {
            states += store.read().operations.last().state
            cards += alarm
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
            cards.remove(alarm)
        }
    }
    private val session = PhoneAlarmRun(store, clock)

    @Test fun statesAreDurableBeforeEachAction() = withRecord {
        session.create(alarm, true)
        assertEquals(AlarmState.CREATED, store.read().operations.single().state)
        session.recover()
        assertEquals(listOf(AlarmState.CREATING, AlarmState.SELECTING, AlarmState.DELETING), states)
        assertEquals(listOf(owner), cards)
        assertTrue(Files.notExists(path))
    }

    @Test fun anIncompleteReadStopsBeforeAnyAction() = withRecord {
        complete = false
        assertThrows(IllegalStateException::class.java) { session.create(alarm, true) }
        assertTrue(states.isEmpty())
    }

    @Test fun leadTimeIsCheckedAgainAfterReservation() = withRecord {
        current = now.plusHours(2)
        assertThrows(IllegalArgumentException::class.java) { session.create(alarm, true) }
        assertTrue(states.isEmpty())
    }

    @Test fun neitherAnUnmarkedAdditionNorAnOwnerChangeIsDeleted() = withRecord {
        session.create(alarm, true)
        cards += alarm.copy(label = "other")
        assertThrows(IllegalStateException::class.java) { session.recover() }
        cards.removeAt(cards.lastIndex)
        cards[0] = owner.copy(on = true)
        assertThrows(IllegalStateException::class.java) { session.recover() }
        assertEquals(listOf(AlarmState.CREATING), states)
        assertTrue(Files.exists(path))
    }

    @Test fun refusesTheWrongCardOrMultipleCardsOrAnotherApp() = withRecord {
        session.create(alarm, true)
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
        for (state in listOf(AlarmState.CREATING, AlarmState.SELECTING, AlarmState.DELETING)) withRecord {
            store.write(record.copy(operations = listOf(PhoneOperation(alarm, state))))
            cards += alarm
            session.recover()
            assertEquals(listOf(owner), cards)
            assertTrue(Files.notExists(path))
        }
    }

    @Test fun recoveryDoesNotDeleteACardFromAPlanThatWasNeverSent() = withRecord {
        store.write(record.copy(operations = listOf(PhoneOperation(alarm, AlarmState.PLANNED))))
        cards += alarm
        assertThrows(IllegalStateException::class.java) { session.recover() }
        assertTrue(states.isEmpty())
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
