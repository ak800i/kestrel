package dev.kestrel.eval.device

import dev.kestrel.testavds.AvdRole
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The two kinds of test device (design D1 of sub-project 6), with the name that the results use and the results folder's prefix. */
enum class DeviceKind(val label: String, val folder: String) {
    EMULATOR("kestrel-api37", "kestrel-api37"),
    A71("the A71", "a71"),
}

/**
 * A device that [DeviceGuard] accepted, with its Android API level, and for an emulator the test AVD that it is ([avd]).
 * [label] and [folder] name it in messages and in a results folder's name: the AVD's name for an emulator, the kind's
 * otherwise.
 */
data class TestDevice(val serial: String, val kind: DeviceKind, val sdk: Int, val avd: TestAvd? = null) {
    init {
        require((kind == DeviceKind.EMULATOR) == (avd != null)) { "An emulator has its test AVD, and a phone none." }
    }

    val label: String get() = avd?.name ?: kind.label
    val folder: String get() = avd?.name ?: kind.folder
}

/** A refusal before any run (exit code 2, design D2 of sub-project 6): a device, the live gate or a missing configuration. */
class Refusal(message: String) : Exception(message)

/**
 * Accepts only the shared test AVDs of [avds] (scripts\lib\test-avds.json), when `ro.boot.qemu.avd_name` and the console's
 * `emu avd name` both name the same one, and the Galaxy A71, by its serial and its model (design D3 of sub-project 6). A
 * command states what it [needs] of an AVD: [AvdRole.OWNER] accepts only kestrel-api37, which holds the owner's Google
 * account and Kestrel's Copilot profile, and refuses a clean AVD such as kestrel-api37b at once; [AvdRole.CLEAN] accepts
 * every test AVD but the benchmark AVDs, kestrel-aw and its clones, which run only AndroidWorld; [AvdRole.BENCHMARK] accepts
 * only those, and no phone; a command that serves several roles, such as `egress-setup`, states each of them. The Galaxy
 * S23+ is the owner's daily phone: it is refused with its own message, and no option allows it.
 * Every other device is refused too. A busy emulator sometimes answers a query with nothing, so a refusal is checked twice
 * more, 2 s apart, as Assert-TestDevice does.
 */
class DeviceGuard(private val avds: List<TestAvd>, private val clock: Clock = SystemClock) {
    fun accept(adb: Adb, needs: AvdRole = AvdRole.OWNER): TestDevice = accept(adb, setOf(needs))

    fun accept(adb: Adb, needs: Set<AvdRole>): TestDevice {
        require(needs.isNotEmpty()) { "A command needs at least one role" }
        var state = ""
        var model = ""
        var avd = ""
        repeat(TRIES) { attempt ->
            if (attempt > 0) clock.sleep(RETRY)
            state = answer { adb.host(listOf("get-state"), QUICK) }
            if (state != "device") return@repeat
            model = answer { adb.shell("getprop ro.product.model", QUICK) }
            avd = answer { adb.shell("getprop ro.boot.qemu.avd_name", QUICK) }
            if (model.startsWith(DAILY_PHONE)) {
                throw Refusal("Refusing ${adb.serial}: it is the owner's Galaxy S23+ ($model), which :tools:eval never uses.")
            }
            val testAvd = avds.firstOrNull { it.name == avd }?.takeIf { consoleName(adb) == it.name }
            if (testAvd != null && needs.none { testAvd.role.serves(it) }) throw Refusal(refusal(adb.serial, testAvd, needs.first()))
            val kind = when {
                testAvd != null -> DeviceKind.EMULATOR
                needs.any { it != AvdRole.BENCHMARK } && adb.serial == A71_SERIAL && model.startsWith(A71_MODEL) -> DeviceKind.A71
                else -> null
            }
            if (kind != null) {
                val sdk = answer { adb.shell("getprop ro.build.version.sdk", QUICK) }.toIntOrNull()
                    ?: throw Refusal("${adb.serial} did not say its Android version.")
                return TestDevice(adb.serial, kind, sdk, testAvd)
            }
        }
        if (state != "device") throw Refusal("Device ${adb.serial} is not connected.")
        val names = avds.filter { avd -> needs.any { avd.role.serves(it) } }.joinToString(", ") { it.name }
        val uses = if (needs == setOf(AvdRole.BENCHMARK)) "the benchmark AVDs $names" else "the test AVDs $names and the Galaxy A71"
        throw Refusal("Refusing ${adb.serial} (model '$model', AVD '$avd'). This command of :tools:eval runs only on $uses.")
    }

    /** Why the test AVD [avd] on [serial] does not serve what the command [needs], as Assert-TestDevice says it. */
    private fun refusal(serial: String, avd: TestAvd, needs: AvdRole): String = when {
        avd.role == AvdRole.BENCHMARK -> "Refusing $serial (${avd.name}): ${avd.name} runs only AndroidWorld (docs/testing.md, the test AVDs)."
        needs == AvdRole.OWNER ->
            "Refusing $serial (${avd.name}): this command needs the owner's AVD ${owner().name}, which holds his Google account and Kestrel's " +
                "Copilot profile, and ${avd.name} is a clean AVD, which never holds them (docs/testing.md, the test AVDs)."
        else -> "Refusing $serial (${avd.name}): this command needs a benchmark AVD (${benchmarks().joinToString { it.name }}), which only AndroidWorld uses (docs/testing.md, the test AVDs)."
    }

    private fun owner(): TestAvd = avds.single { it.role == AvdRole.OWNER }

    private fun benchmarks(): List<TestAvd> = avds.filter { it.role == AvdRole.BENCHMARK }

    private fun answer(call: () -> ShellResult): String = try {
        call().out.trim()
    } catch (e: AdbException) {
        ""
    }

    companion object {
        const val A71_SERIAL = "R58N66RVD7Z"
        const val A71_MODEL = "SM-A715F"
        const val DAILY_PHONE = "SM-S916"
        private const val TRIES = 3
        private val RETRY = 2.seconds
        internal val QUICK = 30.seconds

        /** The AVD name that the emulator's console gives, from the first line of `emu avd name`, or "" without one within [timeout]. */
        fun consoleName(adb: Adb, timeout: Duration = QUICK): String = try {
            adb.host(listOf("emu", "avd", "name"), timeout).out.lineSequence().firstOrNull()?.trim().orEmpty()
        } catch (e: AdbException) {
            ""
        }
    }
}
