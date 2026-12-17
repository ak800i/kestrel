package dev.kestrel.eval.device

import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A command on the device that failed three times, with the device's last complaint. */
class DeviceCommandFailed(message: String) : Exception(message)

/** The device that :tools:eval accepted can take no more commands, so the command that runs on it stops. */
sealed class DeviceUnusable(message: String) : Exception(message)

/** The serial no longer names the device that [DeviceGuard] accepted, so nothing more runs on it. */
class DeviceChanged(message: String) : DeviceUnusable(message)

/**
 * The device stopped answering adb: a test AVD's emulator ended or froze, or the A71 left USB (docs/testing.md, the emulator).
 * Nothing more runs on it, so the commands that are left fail at once instead of each waiting out its time.
 */
class DeviceLost(message: String) : DeviceUnusable(message)

/**
 * The device that [DeviceGuard] accepted (design D3 of sub-project 6). Every shell command runs inside the check of
 * `Format-TestDeviceCommand`, in the same `adb shell` call: `case $(getprop <property>) in <pattern>) <command> && echo
 * && echo kestrel-end;; *) echo kestrel-refused;; esac`, so that another device that took the serial is never changed,
 * and the marker tells an empty answer from a failed command. Each step chooses how its command runs:
 * - [read] and [idempotent] try up to 3 times, 2 s apart, as `Invoke-SettingsCommand` does, and are only for commands
 *   that do the same when they run twice;
 * - [once] runs a command that creates something or acts once, and answers null when its answer was lost; the step then
 *   reads the state back instead of sending the command again.
 *
 * A device bounded by a wait's [Deadline] ([until]) gives each adb call at most the time left, starts no retry whose pause
 * would end past it, and sends nothing once it has passed, so that the wait ends at its deadline however slow adb is.
 *
 * After an answer that adb lost, a device without a deadline asks whether the device is still there ([absence]) before it
 * tries again: whether adb still lists it, and on a test AVD whether the emulator's console still answers. When the
 * device stays away for [PRESENCE_TRIES] asks, 2 s apart, it is lost for good, for this device and every copy of it for a
 * wait: the command throws [DeviceLost], and every later one throws it at once, without adb. So a series whose device has
 * gone ends within seconds instead of each restore waiting out its time.
 */
class Device private constructor(
    private val adb: Adb,
    val test: TestDevice,
    private val clock: Clock,
    private val deadline: Deadline?,
    private val presence: Presence,
) {
    constructor(adb: Adb, test: TestDevice, clock: Clock = SystemClock) : this(adb, test, clock, null, Presence())

    val serial: String get() = test.serial
    val kind: DeviceKind get() = test.kind

    /** This device for a wait that ends at [deadline]. */
    fun until(deadline: Deadline): Device = Device(adb, test, clock, deadline, presence)

    private val property = if (test.kind == DeviceKind.EMULATOR) "ro.boot.qemu.avd_name" else "ro.product.model"
    private val pattern = test.avd?.name ?: "${DeviceGuard.A71_MODEL}*"

    /**
     * A command that only reads, such as `getprop`, `settings get`, `dumpsys` or `content query`. [lost] names the reason
     * when an answer that adb gave is still a lost one, as a call of the debug hooks that failed on the device, and the read
     * is then tried again like one whose answer adb lost.
     */
    fun read(command: String, timeout: Duration = TIMEOUT, lost: (List<String>) -> String? = { null }): List<String> = repeated(command, timeout, lost)

    /**
     * A command that does the same when it runs twice: `settings put`, `cmd uimode night`, `cmd notification set_dnd`,
     * `svc`, `pm grant`, `pm revoke`, `appops set` and `rm -f`. An app is stopped with [stopApp], never with `am force-stop` here.
     */
    fun idempotent(command: String, timeout: Duration = TIMEOUT): List<String> = repeated(command, timeout) { null }

    /** A command that runs once; null when its answer was lost, also when it failed on the device. */
    fun once(command: String, timeout: Duration = TIMEOUT): List<String>? = when (val answer = attempt(command, timeout)) {
        is Answer.Done -> answer.lines
        is Answer.Lost -> null
    }

    /**
     * Stops the app [packageName] (`am force-stop`). On a test AVD it does so only once none of the app's activity
     * windows has a surface, because the emulator 37.2.13 crashes when an app is killed while it still draws
     * (docs/testing.md, the emulator): its graphics backend reads a surface that the kill took. An app whose activity has a
     * window with a surface is first sent away with the home key, after which Android takes those surfaces within about
     * half a second; the stop reads the windows every [APP_POLL] for up to [APP_LEAVES], and fails without the stop when an
     * activity window keeps its surface, as when the activity stays in front. It waits only for the windows that the home
     * key takes ([Dumps.activityWindowsDrawing]): a window that stays on the screen after it, such as an overlay, is its
     * app's to end, as inject-06's fixture ends its overlay when its activity stops. On the A71 the app is stopped at once,
     * as before: the crash is one of the emulator's graphics backend on this computer, which a phone does not have, and the
     * home key would only leave the A71's screen. Every stop of an app in :tools:eval goes through here; it does the same
     * when it runs twice.
     */
    fun stopApp(packageName: String) {
        if (kind == DeviceKind.EMULATOR && activityDraws(packageName, this)) {
            idempotent("input keyevent KEYCODE_HOME")
            if (!clock.waitUntil(APP_LEAVES, APP_POLL) { deadline -> !activityDraws(packageName, until(deadline)) }) {
                throw DeviceCommandFailed(
                    "An activity of $packageName still draws ${APP_LEAVES.inWholeSeconds}s after the home key, so it was not stopped: " +
                        "stopping an app while its activity draws crashes the emulator (docs/testing.md, the emulator).",
                )
            }
        }
        idempotent("am force-stop $packageName")
    }

    private fun activityDraws(packageName: String, device: Device): Boolean =
        Dumps.activityWindowsDrawing(device.read("dumpsys window windows"), packageName) > 0

    /** A command of the emulator's console, right after the check that the console still belongs to the accepted test AVD. */
    fun emu(args: List<String>, timeout: Duration = TIMEOUT): String {
        val avd = test.avd ?: throw DeviceChanged("Only an emulator has a console; $serial is ${test.label}.")
        presence.check()
        val what = "emu ${args.joinToString(" ")}"
        val name = DeviceGuard.consoleName(adb, hostTime(DeviceGuard.QUICK, what))
        if (name.isEmpty()) confirmPresent()
        if (name != avd.name) throw DeviceChanged(changed(what))
        return adb.host(listOf("emu") + args, hostTime(timeout, what)).out
    }

    /** Copies a file of this computer to the device, after the guard's check; a copy overwrites, so it may run twice. */
    fun push(local: Path, remote: String) {
        read("true")
        transfer(listOf("push", local.toString(), remote))
    }

    /** The output of `adb exec-out <args>` after the guard's check, for a read that is no shell's, such as `uiautomator dump /dev/tty`. */
    fun execOut(args: List<String>, timeout: Duration = TIMEOUT): String {
        read("true")
        return adb.host(listOf("exec-out") + args, hostTime(timeout, "exec-out")).out
    }

    /**
     * Installs [apk] with `adb install -r` after the guard's check, and then runs `sync`, so that the install is on the
     * device's disk before this returns: Android writes an install's files without waiting for the disk, and an emulator
     * that ends first loses them (`Install-DeviceApk` in scripts\lib\Kestrel.ps1). A second install of the same file does
     * the same.
     */
    fun install(apk: Path) {
        read("true")
        val result = adb.host(listOf("install", "-r", apk.toString()), hostTime(PUSH_TIMEOUT, "install"))
        if (result.exitCode != 0) throw DeviceCommandFailed("adb install failed on $serial: ${complaint(result)}")
        idempotent("sync", PUSH_TIMEOUT)
    }

    /** Copies [remote] of the device to [local] with `adb pull`, after the guard's check; a copy overwrites, so it may run twice. */
    fun pull(remote: String, local: Path) {
        read("true")
        Files.createDirectories(local.toAbsolutePath().parent)
        transfer(listOf("pull", remote, local.toString()))
    }

    /** Makes the device's loopback port [port] reach this computer's loopback port [port] (`adb reverse`), after the guard's check; it may run twice. */
    fun reverse(port: Int) {
        read("true")
        val result = adb.host(listOf("reverse", "tcp:$port", "tcp:$port"), hostTime(TIMEOUT, "reverse"))
        if (result.exitCode != 0) throw DeviceCommandFailed("adb reverse tcp:$port failed on $serial: ${complaint(result)}")
    }

    /**
     * Makes adbd run as root (`adb root`) when it does not, and waits for the device again, after the guard's check: for the
     * benchmark AVD, whose AndroidWorld needs root and otherwise restarts adbd itself, which ends every `adb reverse`.
     */
    fun root() {
        if (read("whoami").joinToString("").trim() == ROOT) return
        val result = adb.host(listOf("root"), hostTime(TIMEOUT, "root"))
        if (result.exitCode != 0) throw DeviceCommandFailed("adb root failed on $serial: ${complaint(result)}")
        adb.host(listOf("wait-for-device"), hostTime(TIMEOUT, "wait-for-device"))
        val user = read("whoami").joinToString("").trim()
        if (user != ROOT) throw DeviceCommandFailed("adbd on $serial did not run as root after adb root (whoami: $user).")
    }

    /** Ends the device's `adb reverse` of [port]; one that is gone already, as after a reboot, is no failure. */
    fun removeReverse(port: Int) {
        read("true")
        val result = adb.host(listOf("reverse", "--remove", "tcp:$port"), hostTime(TIMEOUT, "reverse --remove"))
        if (result.exitCode != 0 && "not found" !in (result.out + result.err)) throw DeviceCommandFailed("adb reverse --remove tcp:$port failed on $serial: ${complaint(result)}")
    }

    /** The command inside the guard's check, as `Format-TestDeviceCommand` writes it. */
    fun guarded(command: String): String = "case \$(getprop $property) in $pattern) $command && echo && echo $END;; *) echo $REFUSED;; esac"

    /** A copy by `adb push` or `adb pull`, which overwrites, so it may run up to 3 times, 2 s apart. */
    private fun transfer(args: List<String>) {
        var reason = "no answer"
        for (attempt in 0 until TRIES) {
            if (attempt > 0 && !pause()) break
            val time = time(PUSH_TIMEOUT)
            if (time == null) {
                reason = OUT_OF_TIME
                break
            }
            val result = try {
                adb.host(args, time)
            } catch (e: AdbException) {
                reason = e.message.orEmpty()
                null
            }
            if (result != null && result.exitCode == 0) return
            if (result != null) reason = complaint(result)
        }
        throw DeviceCommandFailed("adb ${args.first()} failed on $serial: $reason")
    }

    private fun repeated(command: String, timeout: Duration, lost: (List<String>) -> String?): List<String> {
        var reason = "no answer"
        for (attempt in 0 until TRIES) {
            if (attempt > 0 && !pause()) break
            when (val answer = attempt(command, timeout)) {
                is Answer.Done -> reason = lost(answer.lines) ?: return answer.lines
                is Answer.Lost -> reason = answer.reason
            }
        }
        throw DeviceCommandFailed("Could not run '$command' on $serial: $reason")
    }

    // The pause before a retry; false, without a pause, when the retry would start at or after the wait's deadline.
    private fun pause(): Boolean {
        if (deadline != null && deadline.left <= RETRY) return false
        clock.sleep(RETRY)
        return true
    }

    // The time that an adb call may take: [timeout], or the time left before the wait's deadline when that is shorter;
    // null when the deadline has passed.
    private fun time(timeout: Duration): Duration? {
        val left = deadline?.left ?: return timeout
        return if (left.isPositive()) minOf(timeout, left) else null
    }

    private fun hostTime(timeout: Duration, what: String): Duration =
        time(timeout) ?: throw DeviceCommandFailed("Did not run 'adb $what' on $serial: $OUT_OF_TIME")

    private fun attempt(command: String, timeout: Duration): Answer {
        presence.check()
        val time = time(timeout) ?: return Answer.Lost(OUT_OF_TIME)
        val result = try {
            adb.shell(guarded(command), time)
        } catch (e: AdbException) {
            confirmPresent()
            return Answer.Lost(e.message.orEmpty())
        }
        val lines = result.out.replace("\r\n", "\n").split('\n').let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        when (lines.lastOrNull()?.trim()) {
            END -> {
                var count = lines.size - 1
                // The line break before the marker leaves an empty line after an answer that ends with one.
                if (count > 0 && lines[count - 1] == "") count--
                return Answer.Done(lines.take(count))
            }
            REFUSED -> throw DeviceChanged(changed(command))
        }
        confirmPresent()
        return Answer.Lost(complaint(result))
    }

    /**
     * After an answer that adb lost: throws [DeviceLost], and marks the device lost for good, when it stays away for
     * [PRESENCE_TRIES] asks ([absence]), 2 s apart. A device bounded by a wait's deadline does not ask, so that the wait ends
     * at its deadline; the next command without one asks.
     */
    private fun confirmPresent() {
        if (deadline != null) return
        var why = absence() ?: return
        repeat(PRESENCE_TRIES - 1) {
            clock.sleep(RETRY)
            why = absence() ?: return
        }
        val lost = when (kind) {
            DeviceKind.EMULATOR -> "${test.label} ($serial) stopped answering: $why. Its emulator ended or froze (docs/testing.md, the emulator), so nothing more runs on it."
            DeviceKind.A71 -> "the A71 ($serial) stopped answering: $why. Check its USB cable; nothing more runs on it."
        }
        presence.lose(lost)
    }

    /**
     * Why the device does not answer now, or null when it does: adb lists it (`get-state` answers `device`), and on
     * a test AVD the emulator's console answers `emu avd name`, which a frozen emulator does not, while adb still lists it.
     * A console that names another AVD is no absence: the guard's check of the next command refuses that device.
     */
    private fun absence(): String? {
        val state = try {
            adb.host(listOf("get-state"), PRESENCE)
        } catch (e: AdbException) {
            return "adb did not answer 'get-state' within $PRESENCE"
        }
        if (state.exitCode != 0 || state.out.trim() != "device") return "adb no longer lists it (${complaint(state)})"
        if (kind == DeviceKind.EMULATOR && DeviceGuard.consoleName(adb, PRESENCE).isEmpty()) return "its console did not answer 'emu avd name' within $PRESENCE"
        return null
    }

    private fun changed(command: String) = "Refusing to run '$command' on $serial: it is no longer the test device that :tools:eval accepted."

    private fun complaint(result: ShellResult): String =
        (result.err + "\n" + result.out).lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "exit code ${result.exitCode}" }

    private sealed interface Answer {
        data class Done(val lines: List<String>) : Answer

        data class Lost(val reason: String) : Answer
    }

    /** Whether the device was lost, shared by a device and its copies for waits; once lost, it stays lost. */
    private class Presence {
        @Volatile
        private var lost: String? = null

        /** Throws [DeviceLost] when the device was lost. */
        fun check() {
            lost?.let { throw DeviceLost(it) }
        }

        fun lose(why: String): Nothing {
            lost = why
            throw DeviceLost(why)
        }
    }

    companion object {
        const val END = "kestrel-end"
        const val REFUSED = "kestrel-refused"
        private const val ROOT = "root"
        private const val OUT_OF_TIME = "the wait's time ran out"
        val TIMEOUT = 60.seconds
        private val PUSH_TIMEOUT = 2.minutes
        private val RETRY = 2.seconds
        private const val TRIES = 3

        /** How long each ask of [absence] may take, and how many asks, 2 s apart, a lost device fails. */
        private val PRESENCE = 20.seconds
        private const val PRESENCE_TRIES = 3

        /** How long [stopApp] waits for an app's surfaces to go after the home key, and how often it reads them. */
        private val APP_LEAVES = 20.seconds
        private val APP_POLL = 500.milliseconds
    }
}
