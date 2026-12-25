package dev.kestrel.eval.run

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.task.Fixtures
import kotlin.time.Duration.Companion.seconds

/**
 * What every run needs, checked before the first run (design D5 and D7 of sub-project 6): Kestrel's debug build and, for
 * the fixtures, `:testapp` installed as the worktree builds it (through [Installer] when missing or when the installed APK is
 * not the build's, plan 8E's final fix round; `:testapp` leaves the A71 again when the tool
 * installed it there, as install.ps1 says the session that installs it must), its accessibility service on, the screen kept
 * on while the device is plugged in ("Stay awake", with a restore), test mode on
 * (turned on with a restore when it is off, so that the work goes on without the owner) and Kestrel listening. The hooks'
 * content call starts Kestrel's process itself, also after a force-stop. A problem is a [Refusal], before any run.
 */
class Preflight(
    private val device: Device,
    private val hooks: Hooks,
    private val restores: Restores,
    private val clock: Clock,
    private val installer: Installer,
    private val conversations: ConversationGuard,
) {
    fun prepare(needsTestApp: Boolean, dryClock: Boolean = false, checkBuild: () -> Unit = {}) {
        if (!installed(KESTREL)) installer.install(device.serial, testApp = false)
        if (!ScreenBinding.bound(hooks, clock)) {
            throw Refusal("Kestrel's accessibility service is off on ${device.serial}: it was not bound within ${ScreenBinding.WITHIN.inWholeSeconds} s. Turn it on first.")
        }
        checkBuild()
        if (needsTestApp) prepareTestApp()
        stayAwake()
        conversationHooks()
        testModeOn()
        if (dryClock && hooks.voiceState()["mode"] == "off") startSilent()
        try {
            waitListening()
        } catch (e: IllegalStateException) {
            throw Refusal(e.message.orEmpty())
        }
    }

    /**
     * Waits up to 90 s until Kestrel listens: before the first run, and before each run, because Kestrel's process may
     * have ended since the run before, as when it crashed; Android then binds its accessibility service again and Kestrel
     * goes back to its stored listening mode by itself. No step or restore takes back one of Kestrel's permissions or its
     * notification access, which would end its process too: they are the evaluation's kept set ([EvalPermissions]). The wait
     * keeps plan 7G's rule for every wait: each read gets only the time that is left, so a slow adb cannot stretch it, and
     * an answer that Kestrel or adb did not give is "not yet", read again within the wait.
     */
    fun waitListening() {
        val listening = clock.waitUntil(LISTENING, LISTENING_EVERY) { deadline ->
            unlessLost { hooks.until(deadline).voiceState() }?.get("mode") == "listening"
        }
        check(listening) { "Kestrel is not listening on ${device.serial}. Turn on its accessibility service and listening first." }
    }

    private var temporary = false

    private fun startSilent() {
        val what = "temporary listening for the protected dry run"
        val help = "Turn Kestrel off and clear the evaluation microphone."
        restores.push(what, help) {
            stopTemporary()
            check(hooks.evaluationClip(quiet = false)["selected"] == "own") { "The microphone was not restored." }
        }
        restores.change(what, help) {
            check(hooks.evaluationClip(quiet = true)["selected"] == "silent") { "The silent input was not selected." }
            checkNotNull(device.once("am start -W -n dev.kestrel/.app.MainActivity"))
            temporary = true
            hooks.voiceSend("toggle")
        }
    }

    fun stopTemporary() {
        if (!temporary) return
        hooks.voiceSend("off")
        check(
            clock.waitUntil(30.seconds, 1.seconds) { deadline ->
                unlessLost { hooks.until(deadline).voiceState() }?.get("mode") == "off"
            },
        ) { "Kestrel did not return to off." }
        temporary = false
    }

    private fun testModeOn() {
        if (hooks.state()["testMode"] == "on") return
        restores.push("test mode off again on ${device.serial}", "Run: scripts\\hook.ps1 -Serial ${device.serial} test-mode -On false") {
            try {
                hooks.testMode(false)
            } catch (e: HookLost) {
                check(hooks.state()["testMode"] == "off") { "test mode is still on" }
            }
        }
        try {
            hooks.testMode(true)
        } catch (e: HookLost) {
            // Read back below.
        }
        if (hooks.state()["testMode"] != "on") throw Refusal("Test mode did not turn on on ${device.serial}.")
    }

    private fun installed(packageName: String): Boolean = Dumps.packageListed(device.read("pm list packages $packageName"), packageName)

    // The evaluation is the owner, who is there for the whole series: the screen stays on while the device is plugged in,
    // also when a task's setup shortens the screen's timeout, because Kestrel keeps a goal's final words for an owner whose
    // screen is off and holds his conversation open until he is back (design 6.4 of sub-project 7). Its restore is pushed
    // before the series' cleanup of the hooks' conversations, so it runs after that cleanup, with the screen still on.
    private fun stayAwake() {
        val before = device.read("settings get global $STAY_ON").joinToString("").trim()
        val undo = if (before == "null") "settings delete global $STAY_ON" else "settings put global $STAY_ON $before"
        val byHand = "Run: adb -s ${device.serial} shell $undo"
        restores.push("the setting \"Stay awake\" as before on ${device.serial}", byHand) { device.idempotent(undo) }
        restores.change("the screen kept on on ${device.serial}", byHand) { device.idempotent("svc power stayon true") }
    }

    // The fixture app as the worktree builds it: installed when it is missing, and again when the installed APK is not the
    // build's, since its versionCode never changes (plan 8E's final fix round). It leaves the A71 again only when the
    // tool installed it there.
    private fun prepareTestApp() {
        if (installed(Fixtures.PACKAGE)) {
            if (installedFingerprint(Fixtures.PACKAGE) != installer.testAppFingerprint()) installer.install(device.serial, testApp = true)
            return
        }
        if (device.kind == DeviceKind.A71) {
            restores.push(":testapp removed from the A71", "Run: adb -s ${device.serial} uninstall ${Fixtures.PACKAGE}") {
                if (installed(Fixtures.PACKAGE)) device.once("pm uninstall ${Fixtures.PACKAGE}")
                check(!installed(Fixtures.PACKAGE)) { ":testapp is still installed on the A71." }
            }
        }
        installer.install(device.serial, testApp = true)
    }

    // The SHA-256 of [packageName]'s installed APK, which Android keeps byte for byte as it was installed; null when it
    // cannot be read, which no build's fingerprint equals.
    private fun installedFingerprint(packageName: String): String? {
        val path = device.read("pm path $packageName").firstOrNull { it.startsWith("package:") }?.removePrefix("package:")?.trim() ?: return null
        return device.read("sha256sum '$path'").firstOrNull()?.substringBefore(' ')?.takeIf { it.matches(SHA256) }
    }

    // Every run closes Kestrel's open conversation first, stops a goal that it left open and deletes the hooks' own
    // conversations after it (ConversationGuard, design 14.1 of sub-project 7), which a build from before plan 7D cannot
    // answer, nor one without plan 7F's delete-typed. delete-typed here also deletes what an earlier series left, and the
    // series' cleanup, a restore with the series' guard, deletes what this one's runs leave, and only that.
    private fun conversationHooks() {
        val state = try {
            hooks.conversationState()
        } catch (e: HookError) {
            null
        }
        if (state == null || state["open"] == null) refuse("conversation-state", "plan 7D of sub-project 7")
        // The series' cleanup ends only the hooks' own conversation: it reads their mark (typed=) and ends the quiet time
        // with do=expire-typed, which Kestrel's build of plan 7G gives with it.
        if (state["typed"] == null) refuse("conversation-state's typed= and conversation-control do=expire-typed", "plan 7G of sub-project 7")
        // A run's restore stops the hooks' own request too, which only a build that answers request= shows.
        if (state["request"] == null) refuse("conversation-state's request=", "plan 7G of sub-project 7")
        // A run's restore stops only the hooks' own work, a goal or Kestrel's own request, through goal-control
        // do=stop-typed, which Kestrel checks on the conversation's loop. Here it stops nothing, unless an earlier series
        // left work of the hooks' running.
        val stop = try {
            hooks.stopTyped()["stop"]
        } catch (e: HookError) {
            null
        }
        if (stop == null) refuse("goal-control do=stop-typed", "plan 7G of sub-project 7")
        val deleted = try {
            hooks.deleteTyped()["deleted"]
        } catch (e: HookError) {
            null
        }
        if (deleted == null) refuse("conversation-control do=delete-typed", "plan 7F of sub-project 7")
        // A build without voice-restore is from before plan 7G, and a restart could not wait out Kestrel's guard against a
        // crash loop (CrashGuardPassed).
        val guard = try {
            hooks.voiceRestore()["guard"]
        } catch (e: HookError) {
            null
        }
        if (guard == null) refuse("voice-restore", "plan 7G of sub-project 7")
        restores.push("the hooks' own conversations deleted", "Kestrel > Past conversations: delete the conversations of the series' runs.") {
            conversations.deleteLeft()
        }
    }

    private fun refuse(hook: String, plan: String): Nothing = throw Refusal(
        "Kestrel on ${device.serial} answers no $hook, as a build from before $plan does; install the current debug build with scripts\\install.ps1.",
    )

    private companion object {
        const val KESTREL = "dev.kestrel"
        const val STAY_ON = "stay_on_while_plugged_in"
        val LISTENING = 90.seconds
        val LISTENING_EVERY = 3.seconds
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}
