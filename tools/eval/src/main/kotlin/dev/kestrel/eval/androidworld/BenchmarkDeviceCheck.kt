package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Adb
import dev.kestrel.eval.device.AdbException
import dev.kestrel.eval.device.DeviceGuard
import dev.kestrel.eval.device.Refusal
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The host side's check of the benchmark AVD [avd] (plan 9B, decision 6 and R2-4), which no ordinary app can make on API 33:
 * through adb, with the shell's own rights, it reads the AVD's name twice (the console's `emu avd name` and
 * `ro.boot.qemu.avd_name`), which must both be [avd], the benchmark AVD of the registry that the session's guard accepted
 * (kestrel-aw or a clone of it), that the device is an emulator, that its SIM reaches no carrier (the emulator's RIL, a SIM
 * that is absent, or loaded with the emulator's operator, the emulator's one subscription and the emulator's simulated
 * ICCID, read with `service call iphonesubinfo` [ICCID_CODE], the transaction code of `getIccSerialNumber` on API 33,
 * which Task 2's gate proved on kestrel-aw), and that it holds no Google account, and in the same check the boot id and
 * the uptime that Kestrel's attestation binds to. It fails closed: a read that fails, times out or answers in a form that
 * it does not know refuses with the fact that it could not establish.
 */
class BenchmarkDeviceCheck(private val adb: Adb, private val avd: String, private val timeout: Duration = READ) {
    /** What the check read: each fact by its value or kind, never a value of the owner's (kestrel-aw holds none). */
    data class Facts(
        val avd: String,
        val ril: String,
        val simState: String,
        val operator: String?,
        val emulatorIccid: Boolean?,
        val googleAccounts: Int,
        val bootId: String,
        val uptimeMillis: Long,
    ) {
        /** One line for the console and the trial's manifest. */
        fun line(): String =
            "avd=$avd ril=${ril.replace(' ', '_')} sim=$simState operator=${operator ?: "none"} iccid=${when (emulatorIccid) { null -> "none"; true -> "emulator"; false -> "other" }} " +
                "googleAccounts=$googleAccounts bootId=$bootId uptimeMs=$uptimeMillis"
    }

    fun check(): Facts {
        val console = DeviceGuard.consoleName(adb, timeout)
        val named = prop("ro.boot.qemu.avd_name")
        if (console != avd || named != avd) refuse("the device is not $avd (console '$console', ro.boot.qemu.avd_name '$named')")
        if (prop("ro.kernel.qemu") != "1" && prop("ro.boot.qemu") != "1") refuse("the device does not say that it is an emulator")
        val ril = prop("gsm.version.ril-impl")
        if (!ril.startsWith(EMULATOR_RIL)) refuse("the radio is not the emulator's ('$ril')")
        val sim = prop("gsm.sim.state")
        val (operator, iccid) = when (sim) {
            ABSENT -> null to null
            in LOADED -> loadedSim()
            else -> refuse("the SIM's state '$sim' is not one that the check knows")
        }
        val accounts = googleAccounts(shell("dumpsys account"))
        if (accounts != 0) refuse("the device holds $accounts Google accounts")
        val bootId = shell("cat /proc/sys/kernel/random/boot_id").trim().takeIf { BOOT_ID.matches(it) } ?: refuse("the boot id could not be read")
        val uptime = uptimeMillis(shell("cat /proc/uptime")) ?: refuse("the uptime could not be read")
        return Facts(avd, ril, sim, operator, iccid, accounts, bootId, uptime)
    }

    // A loaded SIM must be the emulator's simulated one, and the device's only subscription.
    private fun loadedSim(): Pair<String, Boolean> {
        val operator = prop("gsm.sim.operator.numeric")
        if (operator != EMULATOR_OPERATOR) refuse("the SIM's operator '$operator' is not the emulator's $EMULATOR_OPERATOR")
        val phones = phones(shell("dumpsys telephony.registry"))
        if (phones != 1) refuse("telephony.registry lists $phones phones, not the emulator's one")
        val iccid = iccid(shell("service call iphonesubinfo $ICCID_CODE s16 com.android.shell")) ?: refuse("the ICCID could not be read")
        if (iccid != EMULATOR_ICCID) refuse("the SIM's ICCID is not the emulator's simulated one")
        return operator to true
    }

    private fun prop(name: String): String = shell("getprop $name").trim()

    private fun shell(command: String): String = try {
        val result = adb.shell(command, timeout)
        if (result.exitCode != 0) refuse("'$command' failed")
        result.out
    } catch (e: AdbException) {
        refuse("'$command' did not answer (${e.message})")
    }

    private fun refuse(reason: String): Nothing = throw Refusal("The benchmark device check refused ${adb.serial}: $reason (plan 9B, decision 6).")

    companion object {
        const val EMULATOR_RIL = "android reference-ril"
        const val EMULATOR_OPERATOR = "310260"

        /** The simulated ICCID of the emulator's SIM on kestrel-aw's API 33 image, read on kestrel-aw in Task 2's gate. */
        const val EMULATOR_ICCID = "89860318640220133897"

        /** IPhoneSubInfo's transaction code of `getIccSerialNumber(callingPackage)` on API 33. */
        const val ICCID_CODE = 12
        const val ABSENT = "ABSENT"

        /** The states of a SIM that the radio loaded: READY, and LOADED, which kestrel-aw's API 33 image reports. */
        val LOADED = setOf("READY", "LOADED")
        private val READ: Duration = 30.seconds
        private val BOOT_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        /** The number of Google accounts in `dumpsys account`, by type only, as Get-GoogleAccountCount reads it. */
        fun googleAccounts(dump: String): Int = dump.lineSequence().count { Regex("""^\s*Account \{.*type=com\.google\}""").containsMatchIn(it) }

        /** The number of phones in `dumpsys telephony.registry`, by its sections' headers `Phone Id=<n>`. */
        fun phones(dump: String): Int = dump.lineSequence().count { Regex("""^\s*Phone Id=\d+\s*$""").matches(it) }

        /** The text of a `service call`'s parcel that holds one string (status 0), or null for an error or another form. */
        fun iccid(parcel: String): String? {
            if (!parcel.trimStart().startsWith("Result: Parcel(")) return null
            // The parcel's words without its addresses ("0x00000010:") and its quoted text: the status first, 0 for success.
            val words = Regex("""(?<!0x)\b[0-9a-f]{8}\b(?!:)""").findAll(parcel.replace(Regex("'[^']*'"), "")).map { it.value }.toList()
            if (words.firstOrNull() != "00000000") return null
            val text = Regex("'([^']*)'").findAll(parcel).joinToString("") { it.groupValues[1] }.replace(".", "").trim()
            return text.takeIf { Regex("[0-9]{18,22}").matches(it) }
        }

        /** The uptime in milliseconds from `/proc/uptime`'s first number, or null. */
        fun uptimeMillis(text: String): Long? = text.trim().substringBefore(' ').toBigDecimalOrNull()?.movePointRight(3)?.toLong()
    }
}
