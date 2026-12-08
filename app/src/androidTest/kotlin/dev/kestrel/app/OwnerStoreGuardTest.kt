package dev.kestrel.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.debug.OwnerStoreRows
import dev.kestrel.app.debug.OwnerStoreSnapshots
import dev.kestrel.app.debug.RoomStoredCustomizations
import dev.kestrel.app.debug.StoredCustomizations
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.testing.testStore
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.AssumptionViolatedException
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.junit.runner.notification.RunNotifier
import org.junit.runners.model.Statement
import java.io.File

/**
 * The owner's store kept around every device test (plan 8H, "Changes to the design" 19; spec 22.9.1): [OwnerStoreGuard]
 * and [OwnerStoreRunnerBuilder] on a database in memory, a key and a snapshot folder of the test's own, never Kestrel's
 * own, and made-up texts only.
 */
@RunWith(AndroidJUnit4::class)
class OwnerStoreGuardTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kestrel.test.owner-store.${System.nanoTime()}"
    private val settingsAlias = "$alias.settings"
    private val database = Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java).build()
    private val rows = RoomCustomizationRows(
        CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), KeystoreErasableKey.of(alias), SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(settingsAlias).get() })),
    )
    private val store = testStore(CustomizationContext.Owner, rows, System::currentTimeMillis)
    private val stored = RoomStoredCustomizations(database)
    private val folder = File(context.cacheDir, "owner-store-guard-test-${System.nanoTime()}").also { it.mkdirs() }
    private val file = File(folder, OwnerStoreSnapshots.FILE)
    private val snapshots = OwnerStoreSnapshots(file, stored)

    @After
    fun cleanUp() {
        Plain.probe = null
        folder.deleteRecursively()
        database.close()
        KeystoreErasableKey.of(alias).erase()
        KeystoreErasableKey.of(settingsAlias).erase()
    }

    // Behaviour 7: a test that adds an item, a revision and a usage row, changes a usage row and deletes a candidate leaves
    // every row as it was, byte for byte, and the snapshot goes once the rows were read back. The deleted rows are the
    // first of their tables, so they come back with new rowids, after the rows that stayed (review I1).
    @Test
    fun everyRowIsBackByteForByteAfterTheTestAndTheSnapshotIsGone() = runBlocking {
        seed()
        val before = stored.read()
        val firstCandidate = before.candidates.first().id
        var ran = false

        guard().evaluate {
            runBlocking {
                assertTrue(file.isFile)
                assertTrue(store.save(OwnEdit(null, "memory/added.md", "- swim = Tuesday\n", null)) is ChangeResult.Done)
                rows.write { tables ->
                    tables.putUsage(UsageRow("added-usage", "added".encodeToByteArray()))
                    tables.putUsage(UsageRow(SECOND_USAGE, "changed".encodeToByteArray()))
                    tables.deleteUsage(USAGE)
                    tables.deleteCandidate(firstCandidate)
                }
                val during = stored.read()
                assertNotEquals(before.items, during.items)
                assertNotEquals(before.revisions, during.revisions)
                assertEquals(before.candidates.size - 1, during.candidates.size)
                assertNotEquals(before.usage, during.usage)
                ran = true
            }
        }

        assertTrue(ran)
        assertEquals(before, stored.read())
        assertFalse(file.exists())
    }

    // Behaviour 8: without a run id, or when the owner's tables cannot be read, the test fails before its body, which does
    // not run, and no snapshot is written.
    @Test
    fun theGuardFailsBeforeTheBodyWithoutARunIdOrWhenTheTablesCannotBeRead() {
        var ran = false
        val body = { ran = true }

        assertThrows(AssertionError::class.java) { guard(run = null).evaluate(body) }
        val unreadable = object : StoredCustomizations by stored {
            override fun read(): OwnerStoreRows = throw IllegalStateException("the tables cannot be read")
        }
        assertThrows(AssertionError::class.java) { guard(snapshots = OwnerStoreSnapshots(file, unreadable)).evaluate(body) }

        assertFalse(ran)
        assertFalse(file.exists())
    }

    // Behaviour 9: a failure to put the rows back is added to the test's own failure as suppressed, and the snapshot stays
    // with its run id for scripts\connected-test.ps1.
    @Test
    fun aFailureToPutTheRowsBackIsAddedToTheTestsOwnFailureAndTheSnapshotStays() = runBlocking {
        seed()
        val failing = object : StoredCustomizations by stored {
            override fun putBack(rows: OwnerStoreRows): Int = throw IllegalStateException("the rows cannot be written")
        }
        val own = AssertionError("the test's own failure")

        val thrown = assertThrows(AssertionError::class.java) { guard(snapshots = OwnerStoreSnapshots(file, failing)).evaluate { throw own } }

        assertSame(own, thrown)
        assertEquals(1, thrown.suppressed.size)
        assertEquals(OwnerStoreSnapshots.State.Present(RUN), snapshots.state())
    }

    // Task 10's review, M2: a skipped test (a failed assumption) whose rows cannot be put back fails by the guard's failure,
    // with the skip suppressed, because JUnit reports nothing that a skip suppresses; the snapshot stays.
    @Test
    fun aFailureToPutTheRowsBackAfterASkippedTestFailsTheTest() = runBlocking {
        seed()
        val failing = object : StoredCustomizations by stored {
            override fun putBack(rows: OwnerStoreRows): Int = throw IllegalStateException("the rows cannot be written")
        }
        val skip = AssumptionViolatedException("the device lacks a part")

        val thrown = assertThrows(AssertionError::class.java) { guard(snapshots = OwnerStoreSnapshots(file, failing)).evaluate { throw skip } }

        assertEquals(listOf<Throwable>(skip), thrown.suppressed.toList())
        assertEquals(OwnerStoreSnapshots.State.Present(RUN), snapshots.state())
    }

    // Behaviour 10: a snapshot that an earlier run left fails the run before any test, and the builder changes no row and
    // not the file.
    @Test
    fun aLeftSnapshotFailsTheRunBeforeAnyTestAndChangesNothing() = runBlocking {
        seed()
        snapshots.take(OTHER_RUN)
        val left = file.readBytes()
        rows.write { it.putUsage(UsageRow(USAGE, "after the run".encodeToByteArray())) }
        val before = stored.read()
        var ran = false
        Plain.probe = { ran = true }

        val failures = run(OwnerStoreRunnerBuilder({ guard() }, { snapshots }), Plain::class.java)

        assertFalse(ran)
        assertEquals(1, failures.size)
        assertEquals(OwnerStoreSnapshots.leftover(OTHER_RUN), failures.single().message)
        assertEquals(before, stored.read())
        assertArrayEquals(left, file.readBytes())
    }

    // Behaviour 11: a round that still runs after the test is waited for; one that runs past the deadline is stopped as the
    // owner's stop does, the test fails, and the rows are put back.
    @Test
    fun aRunningRoundIsWaitedForAndOneThatRunsPastTheDeadlineIsStoppedAndFailsTheTest() = runBlocking {
        seed()
        val before = stored.read()
        val ending = Rounds(runningPolls = 3)

        guard(rounds = ending).evaluate { runBlocking { rows.write { it.putUsage(UsageRow(USAGE, "during".encodeToByteArray())) } } }

        assertEquals(0, ending.left)
        assertEquals(0, ending.stops)
        assertEquals(before, stored.read())

        val endless = Rounds(runningPolls = Int.MAX_VALUE)
        val thrown = assertThrows(AssertionError::class.java) {
            guard(rounds = endless, deadline = 500).evaluate { runBlocking { rows.write { it.putUsage(UsageRow(USAGE, "during".encodeToByteArray())) } } }
        }

        assertEquals(1, endless.stops)
        assertTrue(thrown.message.orEmpty().contains("stopped"))
        assertEquals(before, stored.read())
        assertFalse(file.exists())
    }

    // Behaviour 12: the builder runs a class with no rule of its own inside the guard: its test sees the snapshot of its
    // run, which goes after it.
    @Test
    fun aTestClassWithNoRuleOfItsOwnRunsInsideTheGuard() = runBlocking {
        seed()
        var seen: OwnerStoreSnapshots.State? = null
        Plain.probe = { seen = snapshots.state() }

        val failures = run(OwnerStoreRunnerBuilder({ guard() }, { snapshots }), Plain::class.java)

        assertEquals(emptyList<String>(), failures.map { it.message })
        assertEquals(OwnerStoreSnapshots.State.Present(RUN), seen)
        assertFalse(file.exists())
    }

    // Review I2: a class whose code would run once for the class, outside every test and so outside the guard (@BeforeClass,
    // @AfterClass, @ClassRule), is refused before any of its code runs.
    @Test
    fun aClassWithCodeOutsideItsTestsIsRefusedAndNoneOfItRuns() {
        var ran = 0
        Plain.probe = { ran++ }
        val builder = OwnerStoreRunnerBuilder({ guard() }, { snapshots })

        val failures = listOf(BeforeClassFixture::class.java, AfterClassFixture::class.java, ClassRuleFixture::class.java).map { run(builder, it) }

        assertEquals(listOf(1, 1, 1), failures.map { it.size })
        assertEquals(listOf(true, true, true), listOf("@BeforeClass", "@AfterClass", "@ClassRule").zip(failures) { word, found -> word in found.single().message.orEmpty() })
        assertEquals(0, ran)
        assertFalse(file.exists())
    }

    // An item with its revision, two staged candidates and two usage rows, the first of each written first.
    private suspend fun seed() {
        assertTrue(store.save(OwnEdit(null, "memory/owner.md", "- gate code = blue\n", null)) is ChangeResult.Done)
        val staged = store.stage(
            "trips.zip",
            listOf(
                StagedFile("instructions/trips.instructions.md", "---\ndescription: Trips.\n---\nBook early.\n".encodeToByteArray()),
                StagedFile("instructions/walks.instructions.md", "---\ndescription: Walks.\n---\nGo at dawn.\n".encodeToByteArray()),
            ),
        )
        assertEquals(2, staged.staged.size)
        rows.write { it.putUsage(UsageRow(USAGE, "kept".encodeToByteArray())) }
        rows.write { it.putUsage(UsageRow(SECOND_USAGE, "kept too".encodeToByteArray())) }
    }

    private fun guard(
        run: String? = RUN,
        snapshots: OwnerStoreSnapshots = this.snapshots,
        rounds: OwnerStoreGuard.GoalRounds = Rounds(runningPolls = 0),
        deadline: Long = OwnerStoreGuard.ROUND_DEADLINE_MILLIS,
    ) = OwnerStoreGuard({ snapshots }, { run }, rounds, deadline)

    private fun OwnerStoreGuard.evaluate(body: () -> Unit) = apply(
        object : Statement() {
            override fun evaluate() = body()
        },
        Description.EMPTY,
    ).evaluate()

    // Runs [testClass] through [builder] as the instrumentation would, and returns its failures.
    private fun run(builder: OwnerStoreRunnerBuilder, testClass: Class<*>): List<Failure> {
        val failures = mutableListOf<Failure>()
        val notifier = RunNotifier().apply {
            addListener(
                object : RunListener() {
                    override fun testFailure(failure: Failure) {
                        failures += failure
                    }
                },
            )
        }
        checkNotNull(builder.runnerForClass(testClass)).run(notifier)
        return failures
    }

    // Goal rounds that run for [runningPolls] polls, or until a stop.
    private class Rounds(runningPolls: Int) : OwnerStoreGuard.GoalRounds {
        @Volatile
        var left = runningPolls
            private set

        @Volatile
        var stops = 0
            private set

        override suspend fun settled() = Unit

        override fun running(): Boolean = (left > 0).also { if (it && left != Int.MAX_VALUE) left-- }

        override fun stop() {
            stops++
            left = 0
        }
    }

    /** A test class with no rule of its own, which only the tests above run through the builder (the scan skips nested classes). */
    class Plain {
        @Test
        fun body() {
            touch()
        }

        companion object {
            @Volatile
            var probe: (() -> Unit)? = null

            fun touch() = checkNotNull(probe) { "Only OwnerStoreGuardTest runs this class" }()
        }
    }

    /** A test class with class-level setup, which the builder refuses; only the test above asks for it. */
    class BeforeClassFixture {
        @Test
        fun body() = Plain.touch()

        companion object {
            @BeforeClass
            @JvmStatic
            fun setUp() = Plain.touch()
        }
    }

    /** A test class with class-level teardown, which the builder refuses; only the test above asks for it. */
    class AfterClassFixture {
        @Test
        fun body() = Plain.touch()

        companion object {
            @AfterClass
            @JvmStatic
            fun tearDown() = Plain.touch()
        }
    }

    /** A test class with a class rule, which the builder refuses; only the test above asks for it. */
    class ClassRuleFixture {
        @Test
        fun body() = Plain.touch()

        companion object {
            @ClassRule
            @JvmField
            val rule: TestRule = TestRule { base, _ ->
                Plain.touch()
                base
            }
        }
    }

    private companion object {
        const val RUN = "0123456789abcdef0123456789abcdef"
        const val OTHER_RUN = "fedcba9876543210fedcba9876543210"
        const val USAGE = "kept-usage"
        const val SECOND_USAGE = "second-usage"
    }
}
