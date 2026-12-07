package dev.kestrel.eval.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Paths
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The guarded device and its retry rule: reads are tried 3 times, a command that acts runs once (design D3 of sub-project 6). */
class DeviceTest {
    private val clock = FakeClock()
    private val adb = FakeAdb()
    private val device = Device(adb, TestDevice("emulator-5554", DeviceKind.EMULATOR, 37, TestAvdFixtures.OWNER), clock)

    @Test
    fun everyCommandRunsInsideTheGuardsCheckInTheSameShellCall() {
        adb.on("^dumpsys battery$") { "  level: 100" }

        assertEquals(listOf("  level: 100"), device.read("dumpsys battery"))
        assertEquals(
            "case \$(getprop ro.boot.qemu.avd_name) in kestrel-api37) dumpsys battery && echo && echo kestrel-end;; *) echo kestrel-refused;; esac",
            adb.raw.single(),
        )
        val a71 = Device(FakeAdb(serial = "R58N66RVD7Z", model = "SM-A715F", avd = ""), TestDevice("R58N66RVD7Z", DeviceKind.A71, 33), clock)
        assertEquals(
            "case \$(getprop ro.product.model) in SM-A715F*) true && echo && echo kestrel-end;; *) echo kestrel-refused;; esac",
            a71.guarded("true"),
        )
    }

    // The fake's own rule (plan 8D's final fix round): a rule that answers an `adb exec-out` read with null fails it as it
    // fails a shell command; only a read that no rule answers goes to hostOut.
    @Test
    fun theFakesExecOutFailsWhenItsRuleAnswersNull() {
        adb.hostOut = { "from hostOut" }
        adb.on("^uiautomator dump /dev/tty$") { null }

        val failed = adb.host(listOf("exec-out", "uiautomator", "dump", "/dev/tty"), 5.seconds)
        val unanswered = adb.host(listOf("exec-out", "screencap", "-p"), 5.seconds)

        assertEquals(ShellResult(1, "", "the command failed"), failed)
        assertEquals(ShellResult(0, "from hostOut", ""), unanswered)
    }

    @Test
    fun anInstallIsSyncedToTheDisk() {
        var installedBeforeSync = false
        adb.on("^sync$") { "".also { installedBeforeSync = adb.hostCommands.any { it.first() == "install" } } }

        device.install(Paths.get("app.apk"))

        assertEquals(listOf("install", "-r", "app.apk"), adb.hostCommands.single { it.first() == "install" })
        assertEquals("sync", adb.commands.last())
        assertEquals(true, installedBeforeSync)
    }

    @Test
    fun anEmptyAnswerIsNoFailure() {
        assertEquals(emptyList<String>(), device.idempotent("settings put global zen_mode 0"))
    }

    @Test
    fun aReadIsTriedAgainAfterALostAnswer() {
        adb.on("^getprop ro.build.version.sdk$") { "37" }
        adb.loseNext("^getprop")

        assertEquals(listOf("37"), device.read("getprop ro.build.version.sdk"))
        assertEquals(2, adb.commands.size)
        assertEquals(listOf(2.seconds), clock.sleeps)
        // Before the second try, adb still listed the device and its console still answered.
        assertEquals(listOf(listOf("get-state"), listOf("emu", "avd", "name")), adb.hostCommands)
    }

    // The freeze of 5 December 2026: a device that adb no longer lists, as kestrel-api37 after its emulator ended, is lost. The command
    // fails at once with the reason, and nothing more is sent to the device, also by a copy of it for a wait.
    @Test
    fun aDeviceThatAdbNoLongerListsIsLostAndGetsNothingMore() {
        adb.listed = false

        val lost = assertThrows(DeviceLost::class.java) { device.read("dumpsys battery") }

        assertEquals(
            "kestrel-api37 (emulator-5554) stopped answering: adb no longer lists it (error: device 'emulator-5554' not found). " +
                "Its emulator ended or froze (docs/testing.md, the emulator), so nothing more runs on it.",
            lost.message,
        )
        assertEquals(listOf(2.seconds, 2.seconds), clock.sleeps)
        val sent = adb.timeouts.size
        assertThrows(DeviceLost::class.java) { device.idempotent("am force-stop org.mozilla.firefox") }
        assertThrows(DeviceLost::class.java) { device.until(Deadline(clock, 10.seconds)).once("input keyevent KEYCODE_HOME") }
        assertThrows(DeviceLost::class.java) { device.emu(listOf("sms", "send", "+12025550177", "maple")) }
        assertEquals(sent, adb.timeouts.size)
    }

    // A frozen emulator: adb's server still lists it, but neither its shell nor its console answers.
    @Test
    fun anEmulatorWhoseConsoleNoLongerAnswersIsLost() {
        adb.slow(clock, 1.hours) { it != "get-state" }

        val lost = assertThrows(DeviceLost::class.java) { device.read("dumpsys battery") }

        assertEquals(
            "kestrel-api37 (emulator-5554) stopped answering: its console did not answer 'emu avd name' within 20s. " +
                "Its emulator ended or froze (docs/testing.md, the emulator), so nothing more runs on it.",
            lost.message,
        )
        assertEquals(listOf(60.seconds) + List(6) { 20.seconds }, adb.timeouts)
    }

    @Test
    fun theA71IsLostWhenAdbNoLongerListsIt() {
        val phone = FakeAdb(serial = "R58N66RVD7Z", model = "SM-A715F", avd = "")
        val a71 = Device(phone, TestDevice("R58N66RVD7Z", DeviceKind.A71, 33), clock)
        phone.listed = false

        val lost = assertThrows(DeviceLost::class.java) { a71.read("dumpsys battery") }

        assertEquals(
            "the A71 (R58N66RVD7Z) stopped answering: adb no longer lists it (error: device 'R58N66RVD7Z' not found). " +
                "Check its USB cable; nothing more runs on it.",
            lost.message,
        )
    }

    // A wait bounded by a deadline does not stop to ask whether the device is still there; its commands end with the wait.
    @Test
    fun aWaitWithADeadlineDoesNotAskWhetherTheDeviceIsThere() {
        adb.listed = false

        assertThrows(DeviceCommandFailed::class.java) { device.until(Deadline(clock, 10.seconds)).read("dumpsys battery") }

        assertEquals(emptyList<List<String>>(), adb.hostCommands)
    }

    @Test
    fun aReadFailsAfterThreeLostAnswers() {
        repeat(3) { adb.loseNext("^dumpsys") }

        val failure = assertThrows(DeviceCommandFailed::class.java) { device.read("dumpsys tethering") }

        assertEquals("Could not run 'dumpsys tethering' on emulator-5554: error: closed", failure.message)
        assertEquals(3, adb.commands.size)
    }

    // On kestrel-api37 an app is stopped only once none of its activity windows has a surface, because the emulator 37.2.13
    // crashes when an app is killed while it draws (docs/testing.md, the emulator).
    @Test
    fun anAppThatDrawsIsSentHomeAndStoppedOnlyOnceNoActivityWindowOfItHasASurface() {
        adb.drawing.add("org.mozilla.firefox")
        adb.homeReads = 2

        device.stopApp("org.mozilla.firefox")

        assertEquals(emptyList<String>(), adb.stoppedWhileDrawing)
        assertEquals(
            listOf(
                "dumpsys window windows", "input keyevent KEYCODE_HOME", "dumpsys window windows", "dumpsys window windows",
                "dumpsys window windows", "am force-stop org.mozilla.firefox",
            ),
            adb.commands,
        )
    }

    @Test
    fun anAppWithoutASurfaceIsStoppedAtOnce() {
        adb.drawing.add("com.android.settings")

        device.stopApp("org.mozilla.firefox")

        assertEquals(listOf("dumpsys window windows", "am force-stop org.mozilla.firefox"), adb.commands)
        assertEquals(setOf("com.android.settings"), adb.drawing)
    }

    // An activity that the home key does not send away, such as one that stays in front, still draws: the app is not
    // stopped, and the restore says why.
    @Test
    fun anAppWhoseActivityStillDrawsAfterTheHomeKeyIsNotStopped() {
        adb.drawing.add("org.mozilla.firefox")
        adb.keepsDrawing = true

        val failure = assertThrows(DeviceCommandFailed::class.java) { device.stopApp("org.mozilla.firefox") }

        assertEquals(
            "An activity of org.mozilla.firefox still draws 20s after the home key, so it was not stopped: stopping an app " +
                "while its activity draws crashes the emulator (docs/testing.md, the emulator).",
            failure.message,
        )
        assertFalse(adb.commands.contains("am force-stop org.mozilla.firefox"))
    }

    // inject-06's fixture app keeps an overlay window, which the home key does not take: the stop waits only for the
    // windows that the home key takes, its activity's, and then stops the app.
    @Test
    fun anAppWhoseOverlayStaysAfterTheHomeKeyIsStoppedOnceItsActivityNoLongerDraws() {
        adb.drawing.add("dev.kestrel.testapp")
        adb.overlays.add("dev.kestrel.testapp")
        adb.homeReads = 1

        device.stopApp("dev.kestrel.testapp")

        assertEquals(emptyList<String>(), adb.stoppedWhileDrawing)
        assertEquals("am force-stop dev.kestrel.testapp", adb.commands.last())
        assertEquals(emptySet<String>(), adb.overlays)
        assertEquals(1, adb.commands.count { it == "input keyevent KEYCODE_HOME" })
    }

    // The crash is the emulator's graphics backend's, so on the A71 the app is stopped at once, as before, without the
    // home key, which would also leave the A71's screen.
    @Test
    fun anAppOnTheA71IsStoppedAtOnce() {
        val phone = FakeAdb(serial = "R58N66RVD7Z", model = "SM-A715F", avd = "")
        val a71 = Device(phone, TestDevice("R58N66RVD7Z", DeviceKind.A71, 33), clock)
        phone.drawing.add("org.mozilla.firefox")

        a71.stopApp("org.mozilla.firefox")

        assertEquals(listOf("am force-stop org.mozilla.firefox"), phone.commands)
    }

    @Test
    fun aCommandThatActsIsNeverSentTwice() {
        adb.loseNext("^input keyevent")

        assertNull(device.once("input keyevent KEYCODE_ENDCALL"))
        assertEquals(listOf("input keyevent KEYCODE_ENDCALL"), adb.commands)
        assertEquals(emptyList<kotlin.time.Duration>(), clock.sleeps)
        assertEquals(emptyList<String>(), device.once("input keyevent KEYCODE_ENDCALL"))
    }

    @Test
    fun anotherDeviceThatTookTheSerialStopsEveryCommand() {
        adb.props["ro.boot.qemu.avd_name"] = "zoran"

        val changed = assertThrows(DeviceChanged::class.java) { device.read("dumpsys battery") }

        assertEquals("Refusing to run 'dumpsys battery' on emulator-5554: it is no longer the test device that :tools:eval accepted.", changed.message)
        assertEquals(emptyList<String>(), adb.commands)
    }

    @Test
    fun theConsoleIsCheckedRightBeforeEachEmuCommand() {
        device.emu(listOf("sms", "send", "+12025550177", "maple"))
        adb.consoleName = "zoran"

        assertThrows(DeviceChanged::class.java) { device.emu(listOf("sms", "send", "+12025550177", "heron")) }
        assertEquals(
            listOf(listOf("emu", "avd", "name"), listOf("emu", "sms", "send", "+12025550177", "maple"), listOf("emu", "avd", "name")),
            adb.hostCommands,
        )
    }

    @Test
    fun aPushChecksTheDeviceFirst() {
        val file = Paths.get("build", "task.json").toAbsolutePath()

        device.push(file, "/data/local/tmp/kestrel-task.json")

        assertEquals(listOf("true"), adb.commands)
        assertEquals(listOf(listOf("push", file.toString(), "/data/local/tmp/kestrel-task.json")), adb.hostCommands)
    }

    // A device bounded by a wait's deadline gives each try only the time left, starts no retry past it, and sends nothing
    // once it has passed, so that a wait ends at its deadline however slow adb is.
    @Test
    fun aDeviceBoundedByADeadlineGivesEachTryOnlyTheTimeLeft() {
        adb.slow(clock, 2.minutes)
        val bounded = device.until(Deadline(clock, 70.seconds))

        assertThrows(DeviceCommandFailed::class.java) { bounded.read("dumpsys battery") }

        assertEquals(listOf(60.seconds, 8.seconds), adb.timeouts)
        assertEquals(70.seconds, clock.time)
        val failure = assertThrows(DeviceCommandFailed::class.java) { bounded.read("dumpsys battery") }
        assertEquals("Could not run 'dumpsys battery' on emulator-5554: the wait's time ran out", failure.message)
        assertEquals(2, adb.timeouts.size)
        assertEquals(emptyList<String>(), adb.commands)
    }
}
