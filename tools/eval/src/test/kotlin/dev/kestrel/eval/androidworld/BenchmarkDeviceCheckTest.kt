package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.Refusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, decision 6 and R2-4: the host side's check of kestrel-aw passes the emulator's SIM only, and fails closed. */
class BenchmarkDeviceCheckTest {
    @Test
    fun passesTheEmulatorsRilOperatorIccidAndNoAccountAndReadsTheBootIdAndUptime() {
        val facts = BenchmarkDeviceCheck(FakeBenchmarkDevice.adb(), FakeBenchmarkDevice.AVD).check()

        assertEquals("kestrel-aw", facts.avd)
        assertEquals(true, facts.emulatorIccid)
        assertEquals("310260", facts.operator)
        assertEquals(0, facts.googleAccounts)
        assertEquals("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", facts.bootId)
        assertEquals(1_234_560L, facts.uptimeMillis)
        assertTrue(facts.line(), facts.line().startsWith("avd=kestrel-aw ril=android_reference-ril_1.0 sim=LOADED operator=310260 iccid=emulator googleAccounts=0"))
        assertEquals(null, BenchmarkDeviceCheck(FakeBenchmarkDevice.adb(sim = "ABSENT"), FakeBenchmarkDevice.AVD).check().emulatorIccid)
    }

    @Test
    fun checksTheBenchmarkAvdThatItIsGivenSoThatACloneOfKestrelAwPasses() {
        val clone = FakeBenchmarkDevice.adb(avd = "kestrel-aw2")
        assertEquals("kestrel-aw2", BenchmarkDeviceCheck(clone, "kestrel-aw2").check().avd)
        val refusal = assertThrows(Refusal::class.java) { BenchmarkDeviceCheck(clone, FakeBenchmarkDevice.AVD).check() }
        assertTrue(refusal.message, refusal.message!!.contains("the device is not kestrel-aw (console 'kestrel-aw2'"))
    }

    @Test
    fun failsClosedOnEveryFactThatItCannotEstablish() {
        fun refused(adb: FakeAdb, reason: String) {
            val refusal = assertThrows(Refusal::class.java) { BenchmarkDeviceCheck(adb, FakeBenchmarkDevice.AVD).check() }
            assertTrue(refusal.message, refusal.message!!.contains(reason))
        }
        refused(FakeBenchmarkDevice.adb().apply { props["gsm.sim.operator.numeric"] = "22001" }, "operator '22001'")
        refused(FakeBenchmarkDevice.adb(iccid = FakeBenchmarkDevice.OTHER_PARCEL), "ICCID is not the emulator's")
        refused(FakeBenchmarkDevice.adb(registry = "${FakeBenchmarkDevice.REGISTRY}\nPhone Id=1\n"), "lists 2 phones")
        refused(FakeBenchmarkDevice.adb(sim = "PIN_REQUIRED"), "state 'PIN_REQUIRED'")
        refused(FakeBenchmarkDevice.adb(iccid = FakeBenchmarkDevice.ERROR_PARCEL), "ICCID could not be read")
        refused(FakeBenchmarkDevice.adb(iccid = "service: Service iphonesubinfo does not exist"), "ICCID could not be read")
        refused(FakeBenchmarkDevice.adb().apply { on("""^dumpsys telephony\.registry$""") { null } }, "telephony.registry")
        refused(FakeBenchmarkDevice.adb(accounts = "Accounts: 1\n    Account {name=someone, type=com.google}\n"), "1 Google accounts")
        refused(FakeBenchmarkDevice.adb().apply { consoleName = "kestrel-api37" }, "is not kestrel-aw")
        refused(FakeBenchmarkDevice.adb().apply { props["gsm.version.ril-impl"] = "Samsung RIL" }, "not the emulator's")
        refused(FakeBenchmarkDevice.adb().apply { props["ro.kernel.qemu"] = "" }, "emulator")
    }
}
