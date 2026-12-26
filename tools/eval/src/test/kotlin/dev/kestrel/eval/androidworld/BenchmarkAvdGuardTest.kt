package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.FakeClock
import dev.kestrel.eval.device.TestAvdFixtures
import dev.kestrel.eval.device.TestDevice
import dev.kestrel.eval.hook.HookClient
import dev.kestrel.eval.hook.Hooks
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, Task 3: the guard of kestrel-aw around every task aborts on each fact that a benchmark run rests on. */
class BenchmarkAvdGuardTest {
    private var standIn = "standin=off profile=copilot copilot=1 id=profile-1 credential=present"
    private var testMode = "on"
    private val adb: FakeAdb = FakeBenchmarkDevice.adb().apply {
        hook("PROVIDER_STANDIN") { standIn }
        hook("STATE") { "screen=on testMode=$testMode numbers=0" }
    }
    private val guard = BenchmarkAvdGuard(BenchmarkDeviceCheck(adb, FakeBenchmarkDevice.AVD), Hooks(HookClient(Device(adb, TestDevice(adb.serial, DeviceKind.EMULATOR, 33, TestAvdFixtures.BENCHMARK), FakeClock()))))

    private fun aborted(reason: String, body: () -> Unit) {
        val abort = assertThrows(BenchmarkAbort::class.java) { body() }
        assertTrue(abort.message, abort.message!!.contains(reason))
    }

    @Test
    fun aDeviceThatHoldsItsFactsPassesBeforeAndAfter() {
        guard.after(guard.before())
    }

    @Test
    fun aChangedProfileIdAbortsAfterTheTask() {
        val before = guard.before()
        standIn = "standin=off profile=copilot copilot=1 id=profile-2 credential=present"

        aborted("the default profile changed (profile-1 before, profile-2 now)") { guard.after(before) }
    }

    @Test
    fun aGoogleAccountAnotherSimAStandInOrMissingProfileAndTestModeOffAbort() {
        val before = guard.before()
        adb.on("""^dumpsys account$""") { "Accounts: 1\n    Account {name=someone, type=com.google}\n" }
        aborted("1 Google accounts") { guard.after(before) }

        adb.on("""^dumpsys account$""") { FakeBenchmarkDevice.NO_ACCOUNTS }
        adb.props["gsm.sim.operator.numeric"] = "22001"
        aborted("operator '22001'") { guard.before() }

        adb.props["gsm.sim.operator.numeric"] = "310260"
        standIn = "standin=on profile=standin copilot=1 id=profile-9 credential=none"
        aborted("the stand-in") { guard.before() }

        standIn = "standin=off profile=none copilot=0 id=none credential=none"
        aborted("not a Copilot profile with its credential") { guard.before() }

        standIn = "standin=off profile=copilot copilot=1 id=profile-1 credential=present"
        testMode = "off"
        aborted("test mode is off, not on") { guard.before() }
    }
}
