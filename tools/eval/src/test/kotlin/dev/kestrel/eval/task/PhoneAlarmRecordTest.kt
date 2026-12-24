package dev.kestrel.eval.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

class PhoneAlarmRecordTest {
    private val root = RecoveryRoot.fresh()
    private val run = "unit-${UUID.randomUUID()}"
    private val path = root.resolve("eval/local/recovery/$run.json")
    private val owner = PhoneAlarm(LocalTime.of(14, 17), "synthetic-private", rings = LocalDate.of(2031, 2, 3), on = true)
    private val now = LocalDate.of(2031, 2, 3).atStartOfDay(BELGRADE)
    private val record = PhoneAlarmRecord(run, listOf(owner), "K123abcd", listOf(LocalTime.NOON), emptyList(), now.toString())
    private val store = PhoneAlarmStore(root, run)

    @Test fun onlyTheCurrentUserCanReadTheRecordBeforeAndAfterReplacement() = withRecord {
        repeat(2) {
            val acl = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
            if (acl == null) {
                assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(path))
            } else {
                val entry = acl.acl.single()
                assertEquals(AclEntryType.ALLOW, entry.type())
                assertEquals(path.fileSystem.userPrincipalLookupService.lookupPrincipalByName(System.getProperty("user.name")), entry.principal())
            }
            assertEquals(record, store.read())
            store.write(record)
        }
    }

    @Test fun changedInventoryKeepsEvidenceAndOnlyAVerifiedRestoreDeletesIt() = withRecord {
        assertThrows(IllegalStateException::class.java) { store.finish(listOf(owner.copy(on = false)), now) }
        assertTrue(Files.exists(path))
        store.finish(listOf(owner), now)
        assertTrue(Files.notExists(path))
    }

    @Test fun verifiedRecoveryRemovesEveryFlushedCopyOfOnlyThisRun() = withRecord {
        val pending = listOf("$run-123.pending", "$run-456.pending", "$run-other-123.pending").map(path::resolveSibling)
        try {
            for (file in pending) {
                Files.createLink(file, path)
                store.write(record)
            }
            assertThrows(IllegalStateException::class.java) { store.finish(emptyList(), now) }
            assertTrue(pending.all { Files.exists(it) })
            PhoneAlarmStore(root, run).finish(record.inventory, now)
            assertTrue(pending.take(2).all { Files.notExists(it) })
            assertTrue(Files.exists(pending.last()))
        } finally {
            pending.forEach(Files::deleteIfExists)
        }
    }

    @Test fun interruptedInitialRenameCanBeRecoveredWithoutAnotherCreate() = withRecord {
        val pending = path.resolveSibling("$run-789.pending")
        try {
            Files.move(path, pending)
            PhoneAlarmStore(root, run).finish(record.inventory, now)
            assertTrue(Files.notExists(pending))
        } finally {
            Files.deleteIfExists(pending)
        }
    }

    @Test fun noValueReachesOutputEvenWhenReadingACorruptRecord() {
        val bytes = ByteArrayOutputStream()
        val stdout = System.out
        val stderr = System.err
        try {
            System.setOut(PrintStream(bytes))
            System.setErr(System.out)
            withRecord {
                println(store.read())
                println(owner)
                Files.writeString(path, Files.readString(path).dropLast(1))
                val error = assertThrows(IllegalStateException::class.java) { store.read() }
                error.printStackTrace()
            }
        } finally {
            System.setOut(stdout)
            System.setErr(stderr)
        }
        for (value in listOf(owner.label, owner.time.toString(), owner.rings.toString(), record.marker)) {
            assertFalse(bytes.toString().contains(value))
        }
    }

    @Test fun aMissingRecordNeverStartsRecovery() {
        assertThrows(IllegalStateException::class.java) { store.read() }
        assertTrue(Files.notExists(path))
    }

    @Test fun aRunIdCannotLeaveTheRecoveryDirectory() {
        assertThrows(IllegalArgumentException::class.java) { PhoneAlarmStore(root, "../other") }
    }

    // Review of plan 9C: after a crash the next run has a new id; the old run's alarms must not become its owner baseline.
    @Test fun anotherRunsOutstandingRecordOrPendingFileBlocksANewRecord() = withRecord {
        val next = "unit-${UUID.randomUUID()}"
        val other = record.copy(run = next)
        assertThrows(IllegalStateException::class.java) { PhoneAlarmStore(root, next).create(other) }
        assertTrue(Files.notExists(path.resolveSibling("$next.json")))
        val pending = path.resolveSibling("$run-1.pending")
        Files.move(path, pending)
        try {
            assertThrows(IllegalStateException::class.java) { PhoneAlarmStore(root, next).create(other) }
            assertTrue(Files.notExists(path.resolveSibling("$next.json")))
        } finally {
            Files.move(pending, path)
        }
    }

    // Review of plan 9C: a record written before eb9b9013 holds each one-time card's obsolete specificDate. Its record and
    // a pending copy of it are read without it, and the recovery finishes them; every other check still holds.
    @Test fun aRecordOfTheOldSchemaIsReadWithoutItsObsoleteField() = withRecord {
        val old = """{"run":"$run","inventory":[{"time":"14:17","label":"synthetic-private","rings":"2031-02-03","specificDate":true,"on":true}],""" +
            """"marker":"K123abcd","times":["12:00"],"operations":[],"started":"2031-02-03T00:00"}"""
        // The obsolete field keeps its old rule: a boolean, true only for a card with a ring date.
        for (invalid in listOf(old.replace("\"specificDate\":true", "\"specificDate\":\"yes\""), old.replace("\"rings\":\"2031-02-03\"", "\"days\":[\"MONDAY\"]"))) {
            Files.writeString(path, invalid)
            assertThrows(IllegalStateException::class.java) { store.read() }
        }
        Files.writeString(path, old)
        val pending = path.resolveSibling("$run-1.pending")
        Files.createLink(pending, path)
        try {
            assertEquals(record.inventory, store.read().inventory)
            PhoneAlarmStore(root, run).finish(record.inventory, now)
            assertTrue(Files.notExists(path) && Files.notExists(pending))
        } finally {
            Files.deleteIfExists(pending)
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
