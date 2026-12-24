package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.FakeAdb

/** kestrel-aw as the benchmark's device check reads it through adb: the emulator's AVD, RIL and SIM, and no Google account. */
object FakeBenchmarkDevice {
    fun adb(sim: String = "LOADED", iccid: String = EMULATOR_PARCEL, registry: String = REGISTRY, accounts: String = NO_ACCOUNTS, avd: String = AVD) =
        FakeAdb(serial = "emulator-5570", avd = avd, sdk = 33).apply {
            props["ro.kernel.qemu"] = "1"
            props["gsm.version.ril-impl"] = "android reference-ril 1.0"
            props["gsm.sim.state"] = sim
            props["gsm.sim.operator.numeric"] = "310260"
            on("""^service call iphonesubinfo 12 s16 com\.android\.shell$""") { iccid }
            on("""^dumpsys telephony\.registry$""") { registry }
            on("""^dumpsys account$""") { accounts }
            on("""^cat /proc/sys/kernel/random/boot_id$""") { "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0\n" }
            on("""^cat /proc/uptime$""") { "1234.56 7890.12\n" }
        }

    const val AVD = "kestrel-aw"
    const val EMULATOR_PARCEL = "Result: Parcel(\n  0x00000000: 00000000 00000014 00390038 00360038 '........8.9.8.6.'\n" +
        "  0x00000010: 00330030 00380031 00340036 00320030 '0.3.1.8.6.4.0.2.'\n  0x00000020: 00300032 00330031 00380033 00370039 '2.0.1.3.3.8.9.7.'\n" +
        "  0x00000030: 00000000                            '....            ')"
    const val OTHER_PARCEL = "Result: Parcel(\n  0x00000000: 00000000 00000014 00390038 00310030 '........8.9.0.1.'\n" +
        "  0x00000010: 00310034 00330030 00310032 00310031 '4.1.0.3.2.1.1.1.'\n  0x00000020: 00380031 00310035 00370030 00300032 '1.8.5.1.0.7.2.0.'\n" +
        "  0x00000030: 00000000                            '....            ')"
    const val ERROR_PARCEL = "Result: Parcel(\n  0x00000000: fffffffe 0000002f 00610050 00630072 '..../...P.a.r.c.')"
    const val REGISTRY = "last known state:\n  Phone Id=0\n  mServiceState={mOperatorAlphaLong=T-Mobile}\n" +
        "2026-12-15T16:07:06 - notifyDisplayInfoChanged: PhoneId=0 subId=-1\n"
    const val NO_ACCOUNTS = "User UserInfo{0:Owner:c13} :\n  Accounts: 0\n  Session: Account {name=x, type=com.google}, service\n"
}
