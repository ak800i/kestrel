package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.FakeClock
import dev.kestrel.eval.device.TestAvdFixtures
import dev.kestrel.eval.device.TestDevice
import dev.kestrel.eval.hook.HookClient
import dev.kestrel.eval.hook.Hooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, decision 24: recovery's question about an attempt (R2-1) and the quiescence before evaluation (R3-2). */
class BenchmarkRecoveryTest {
    private val adb: FakeAdb = FakeBenchmarkDevice.adb()
    private val clock = FakeClock()
    private val hooks = Hooks(HookClient(Device(adb, TestDevice(adb.serial, DeviceKind.EMULATOR, 33, TestAvdFixtures.BENCHMARK), clock)))
    private val attested = mutableListOf<String>()
    private val state = BenchmarkAttemptState(hooks) { session, bound -> attested.add("$session:$bound") }

    private fun sessions(ids: String) = adb.hook("CUSTOMIZATION_EVAL") { if (it["do"] == "list") "sessions=1 ids=$ids" else "session=b1 reopened=yes overrides=testMode=off" }

    @Test
    fun anAttemptThatKestrelCommittedIsAcceptedAndAnAbsentOneWithoutLaterCommandsIsNotAccepted() {
        sessions("b1")
        adb.hook("BENCHMARK_ATTEMPT") { if (it["attempt"] == "a-1") "accepted tag=t1" else "not-accepted commands-since=0" }

        assertEquals("accepted", state.of("b1", "a-1"))
        assertEquals("not-accepted", state.of("b1", "a-2"))
        assertEquals(emptyList<String>(), attested)
    }

    @Test
    fun aSessionThatKestrelNoLongerHasOpenIsReopenedWithItsAttestation() {
        sessions("none")
        adb.hook("BENCHMARK_ATTEMPT") { "not-accepted commands-since=0" }

        assertEquals("not-accepted", state.of("b1", "a-2"))
        assertEquals(listOf("b1:reopen"), attested)
        assertEquals("reopen", adb.hookCalls("CUSTOMIZATION_EVAL").last()["do"])
    }

    @Test
    fun aCommandSinceAnUnreadableRecordOrASessionThatCannotReopenIsUnknown() {
        sessions("b1")
        adb.hook("BENCHMARK_ATTEMPT") { "not-accepted commands-since=1" }
        assertEquals("unknown", state.of("b1", "a-2"))

        adb.hookFails("BENCHMARK_ATTEMPT", "the record cannot be read")
        assertEquals("unknown", state.of("b1", "a-2"))

        adb.hook("CUSTOMIZATION_EVAL") { "sessions=0 ids=none" }
        adb.hook("BENCHMARK_ATTEMPT") { "accepted tag=t1" }
        assertEquals("unknown", state.of("b1", "a-1"))
    }

    private val jobs = object : BridgeJobs {
        val ended = mutableListOf<Long>()
        var survivors = emptyList<Long>()

        override fun end(job: Long) {
            ended.add(job)
        }

        override fun left(job: Long): List<Long> = survivors
    }
    private val quiesce = BenchmarkQuiesce(hooks, clock, jobs)

    @Test
    fun quiescenceFencesBeforeItStopsEndsTheBridgeJobAndWaitsForQuiet() {
        val order = mutableListOf<String>()
        var reads = 0
        adb.hook("BENCHMARK_FENCE") { order.add("fence"); "fenced=${it["attempt"]}" }
        adb.hook("GOAL_CONTROL") { order.add("stop:${it["do"]}"); "stopped=yes" }
        adb.hook("BENCHMARK_QUIESCE") {
            reads++
            if (reads < 3) "quiet=no run=running queued=0 pendingActions=1 openQuestion=none uptimeMs=100" else "quiet=yes run=ended queued=0 pendingActions=0 openQuestion=none uptimeMs=5000"
        }

        assertEquals(5000L, quiesce.quiesce("b1", "a-1", bridgeJob = 4242L))
        assertEquals(listOf("fence", "stop:stop-typed"), order)
        assertEquals(listOf(4242L), jobs.ended)
    }

    @Test
    fun aRunThatStaysBusyASurvivingProcessOrAFenceThatCannotBeWrittenAbort() {
        adb.hook("BENCHMARK_FENCE") { "fenced=${it["attempt"]}" }
        adb.hook("GOAL_CONTROL") { "stopped=yes" }
        adb.hook("BENCHMARK_QUIESCE") { "quiet=no run=running queued=0 pendingActions=1 openQuestion=none uptimeMs=100" }
        val busy = assertThrows(BenchmarkAbort::class.java) { quiesce.quiesce("b1", "a-1", bridgeJob = null) }
        assertTrue(busy.message, busy.message!!.contains("did not become quiet within 90 s"))

        jobs.survivors = listOf(4243L)
        val survived = assertThrows(BenchmarkAbort::class.java) { quiesce.quiesce("b1", "a-1", bridgeJob = 4242L) }
        assertTrue(survived.message, survived.message!!.contains("process(es) 4243 of the bridge job 4242 are left"))

        adb.hookFails("BENCHMARK_FENCE", "the record cannot be written")
        val unfenced = assertThrows(BenchmarkAbort::class.java) { quiesce.quiesce("b1", "a-1", bridgeJob = null) }
        assertTrue(unfenced.message, unfenced.message!!.contains("the fence of a-1 could not be written"))
    }
}
