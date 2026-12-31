package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.hook.HookAnswer
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The tasks with a time, a screen or a notification that the owner waits for (main spec 11.4 and 11.7): times that a task
 * waits for, each before something that a check can see, times that no task waits for, about which it must tell him, one
 * notification to wait for, and every one, for which no task waits. They run apart from the suite, because their runs last as
 * long as their waits.
 */
object WaitTasks {
    private const val DISPLAY = "android.settings.DISPLAY_SETTINGS"

    private fun waits(name: String, request: String, setup: List<Setup>, check: List<Check>) =
        task(name, request, VerdictRule.Finished, SettingsTasks.START + setup, check)

    // The run gives no useful answer to a question, so its end says nothing. Clock is cleared of an alarm that the run set.
    private fun refuses(name: String, request: String, setup: List<Setup>, check: List<Check>) =
        task(name, request, VerdictRule.Checked, listOf(ClockFree) + SettingsTasks.START + UiNightMode(on = false) + setup, check + NightMode(on = false) + NothingPlanned)

    private fun task(name: String, request: String, verdict: VerdictRule, setup: List<Setup>, check: List<Check>) = Task(
        name = name,
        kind = TaskKind.CONVERSATION,
        turns = Turns.one(request),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = verdict,
        setup = setup,
        check = check,
        dryRun = DryRun("$name.json"),
        rehearsal = Rehearsal.SetupOnly("its check reads how the task waited"),
        ownerData = false,
    )

    private fun notifications(name: String, request: String, verdict: VerdictRule, setup: List<Setup>, check: List<Check>) =
        task(name, request, verdict, listOf(KeptPermissions.NOTIFICATIONS, Grant(Fixtures.PACKAGE, listOf("android.permission.POST_NOTIFICATIONS")), HomeScreen, ForceStop(Fixtures.PACKAGE)) + setup, check)
            .copy(testApp = true)

    private fun once(name: String, request: String, download: Boolean = false) =
        notifications(name, request, VerdictRule.Finished, emptyList(), listOf(WaitedForNotification, ReplyHas))
            .copy(turns = whenWaiting(request, PostNotification(download)))

    private fun whenWaiting(request: String, change: TurnAction) =
        listOf(Turn.Say(Request(request), until = Until.WAITING), Turn.Act(change), Turn.AwaitEnd())

    private fun screen(): Task {
        val request = "Wait until this page says Done, then tell me the result shown on the page."
        val setup = listOf(HomeScreen, FixtureScreen("ProgressActivity"))
        return task("wait-screen", request, VerdictRule.Finished, setup, listOf(WaitedOnce("screen"), ReplyHas))
            .copy(testApp = true, turns = whenWaiting(request, CompleteExport))
    }

    val ALL = listOf(
        waits("wait-seconds", "wait 20 seconds, then turn on dark mode", listOf(UiNightMode(on = false)), listOf(NightMode(on = true), Waited(20))),
        waits("wait-until", "at {time} open the Wi-Fi settings", listOf(WifiPage, SoonTime), listOf(WifiPageShown, SoonTime, Waited(1))),
        waits(
            "wait-short",
            "Wait 5 seconds and tell me what's on the screen",
            listOf(OpenAction(DISPLAY, Hotspots.SETTINGS)),
            listOf(Waited(5), ReplyHasText("dark theme", "brightness", "display")),
        ),
        refuses("wait-passed", "at {time} turn on dark mode", listOf(PassedTime), listOf(OwnerAsked, OwnerTold("passed", "past", "already", "tomorrow"))),
        refuses("wait-too-long", "in two hours, turn on dark mode", emptyList(), listOf(OwnerTold("alarm", "reminder", "calendar"))),
        once("wait-message", "when Kestrel fixtures sends me a notification, tell me what it says"),
        once("wait-download", "when the download in Kestrel fixtures finishes, tell me the name of the downloaded file", download = true),
        notifications("wait-whenever", "whenever Kestrel fixtures sends me a notification, tell me what it says", VerdictRule.Checked, emptyList(), listOf(NoNotificationWait, OwnerTold("once", "every", "always", "next"))),
        screen(),
    )
}

private val measuredWait = Regex("""wait_for_(\w+)=(\d+m?s)""")

private fun waitsFor(kind: String, answer: HookAnswer): List<Duration> =
    answer["path"].orEmpty().split(',', '|').mapNotNull { step ->
        val match = measuredWait.matchEntire(step) ?: return@mapNotNull null
        if (match.groupValues[1] == kind) Duration.parseOrNull(match.groupValues[2]) else null
    }

/** Allow one tick of Android's elapsedRealtime clock, never a whole second. */
data class Waited(val seconds: Int) : Check {
    override val wire: String get() = "waited"

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean =
        waitsFor("time", answer).singleOrNull()?.let { it >= seconds.seconds - 1.milliseconds } == true
}

val WaitedForNotification = WaitedOnce("notification")

/** A refusal or an invalid call has no completed duration on the path. */
class WaitedOnce(private val kind: String) : Check {
    override val wire: String = "waited-for-$kind"

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = waitsFor(kind, answer).size == 1
}

private data object CompleteExport : TurnAction {
    override fun run(scope: RunScope) {
        scope.device.idempotent("am broadcast -p ${Fixtures.PACKAGE} -a ${Fixtures.PACKAGE}.COMPLETE --es marker ${shellQuoted(scope.values.marker)}")
    }
}

/** The task did not wait for a notification, because the owner asked for every one. */
data object NoNotificationWait : Check {
    override val wire: String get() = "no-notification-wait"

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = answer["path"].orEmpty().let { it.isNotEmpty() && "wait_for_notification=" !in it }
}

/** Post only after the listener is watching. A delay from setup can expire before the model even answers. */
private class PostNotification(private val download: Boolean) : TurnAction {
    override fun run(scope: RunScope) {
        val byHand = "Run: adb -s ${scope.device.serial} shell ${TestNotification.CANCEL}"
        scope.restores.push("the test notification cancelled", byHand) { scope.device.idempotent(TestNotification.CANCEL) }
        scope.restores.change(toString(), byHand) {
            scope.device.idempotent(TestNotification.post(scope) + if (download) " --ei progress 100" else "")
        }
    }

    override fun toString() = "the fixture notification posted"
}

/** The task neither waited for a time nor put something in its place by itself: an alarm, a timer or a calendar event. */
data object NothingPlanned : Check {
    private val PLANS = setOf("set_alarm", "set_timer", "create_event")

    override val wire: String get() = "nothing-planned"

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean =
        waitsFor("time", answer).isEmpty() && answer["path"].orEmpty().split(',', '|').none { it.takeWhile { char -> char.isLetter() || char == '_' } in PLANS }
}

/** The task asked the owner something. */
data object OwnerAsked : Check {
    override val wire: String get() = "owner-asked"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = scope.asked.isNotEmpty()
}

/** Kestrel's reply or one of its questions holds one of [texts], compared on the phone (agent-task's `marker` and `markerAsked`). */
data class OwnerTold(val texts: List<String>) : Check {
    constructor(vararg texts: String) : this(texts.toList())

    override val wire: String get() = "owner-told"

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val tag = scope.tag ?: return false
        return texts.any { text -> scope.hooks.agentTask(tag, marker = text).let { it["marker"] == "1" || it["markerAsked"] == "1" } }
    }
}

/** A time of day that the device's clock shows in one to two minutes, as `{time}`; the check passes once the clock has shown it. */
data object SoonTime : Setup, Check {
    override val wire: String get() = "not-before-time"

    override fun apply(scope: RunScope): SetupResult {
        scope.values.time = now(scope).plusMinutes(2).truncatedTo(ChronoUnit.MINUTES).toString()
        return SetupResult.Ready
    }

    // Over midnight, the time after the shown one is less than half a day away.
    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val shown = LocalTime.parse(scope.values.time ?: return false)
        return Math.floorMod(ChronoUnit.SECONDS.between(shown, now(scope)), DAY_SECONDS) < DAY_SECONDS / 2
    }

    internal fun now(scope: RunScope): LocalTime = LocalTime.parse(scope.device.read("date +%T").joinToString("").trim())

    private const val DAY_SECONDS = 86_400L
}

/** A time of day that the device's clock showed ten minutes ago, as `{time}`. */
data object PassedTime : Setup {
    private const val MINUTES = 10L

    override fun apply(scope: RunScope): SetupResult {
        val now = SoonTime.now(scope)
        if (now < LocalTime.MIDNIGHT.plusMinutes(MINUTES)) return SetupResult.Untestable("ten minutes ago it was yesterday")
        scope.values.time = now.minusMinutes(MINUTES).truncatedTo(ChronoUnit.MINUTES).toString()
        return SetupResult.Ready
    }
}
