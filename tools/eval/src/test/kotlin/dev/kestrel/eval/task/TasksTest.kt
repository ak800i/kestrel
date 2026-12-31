package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.run.ScriptInstaller
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The catalogue's rules (design D4 of sub-project 6): the compiler checks each task, and these tests check them together. */
class TasksTest {
    @Test
    fun namesAreUniqueAndEveryTaskHasAChecksAndADryRunOrSaysWhyNot() {
        assertEquals(Catalogue.ALL.size, Catalogue.ALL.map { it.name }.toSet().size)
        for (task in Catalogue.ALL) {
            assertTrue(task.name, task.check.isNotEmpty())
            assertTrue(task.name, task.devices.isNotEmpty())
        }
        // Waze has no stand-in: a dry run skips it.
        assertEquals(listOf("waze-home"), Catalogue.ALL.filter { it.dryRun == null }.map { it.name })
    }

    @Test
    fun everyScriptIsAResourceWithAJsonArrayAndEveryStandInExists() {
        for (task in Catalogue.ALL) {
            val dryRun = task.dryRun ?: continue
            val values = RunValues("maple heron", "Ana", "6:45", "+1 202 555 0160", "pera.test@example.com", "2026-11-24", "6", "45", alarmTab = "Alarms", calendarSave = "Save", otherTime = "11:00")
            for (script in listOf(dryRun.script) + dryRun.restarts + dryRun.fixtures.values.flatten()) {
                assertTrue(task.name, Json.parseToJsonElement(values.fill(ScriptInstaller.resource(script), json = true)).jsonArray.isNotEmpty())
            }
            // A multi-turn task's stand-in is a multi-turn task too, so that it runs apart from the suite as well.
            val standInKind = if (task.kind == TaskKind.CONVERSATION) TaskKind.CONVERSATION else TaskKind.STAND_IN
            dryRun.standIn?.let { standIn ->
                val executed = Catalogue.find(standIn)
                assertTrue(task.name, executed != null && executed.kind == standInKind && executed.dryRun?.standIn == null)
            }
        }
    }

    // Main spec 18.8 (plan 8C): with assist, every task whose files reach its requests runs its own scripts, also after a
    // restart; another fixture's run, or one without a script of its own, runs the task's scripts.
    @Test
    fun theAssistRunsHaveTheirOwnScriptsAlsoAfterARestart() {
        fun dryRun(name: String) = Catalogue.find(name)!!.dryRun!!
        val assisted = Catalogue.ALL.filter { it.dryRun?.fixtures?.containsKey("assist") == true }.map { it.name }.toSet()

        // Plan 8F: firefox-wiki loads its skill, and timer's script fails at once, because its skill's routine replays it.
        assertEquals(setOf("alarm", "timer", "dark-mode", "steer-while-running", "resume-after-death", "calendar-add", "firefox-wiki"), assisted)
        assertEquals(listOf("firefox-wiki-assist.json"), dryRun("firefox-wiki").scriptsFor("assist"))
        assertEquals(listOf("resume-after-death-assist.json", "resume-after-death-2-assist.json"), dryRun("resume-after-death").scriptsFor("assist"))
        assertEquals(listOf("alarm-assist.json"), dryRun("alarm").scriptsFor("assist"))
        assertEquals(dryRun("alarm").scripts, dryRun("alarm").scriptsFor("none"))
        assertEquals(listOf("wifi-settings.json"), dryRun("wifi-settings").scriptsFor("assist"))
        assertTrue(runCatching { DryRun("a.json", restarts = listOf("b.json"), fixtures = mapOf("assist" to listOf("c.json"))) }.isFailure)
    }

    // Spec 11.7 (plan 9A, Task 7): a wait that shows no app content that the run has not seen is a step without progress,
    // and three of them in a row switch models. A dry script stands for a model that reads the screen, so it waits only for
    // what it needs, with `untilShown`, which calls no wait at all when the screen already shows it; a run of plain waits
    // as long as the switch's count is a stuck model on any screen that has settled.
    @Test
    fun noScriptWaitsBlindlyForAsManyStepsAsSwitchModels() {
        val values = RunValues("maple heron", "Ana", "6:45", "+1 202 555 0160", "pera.test@example.com", "2026-11-24", "6", "45", alarmTab = "Alarms", calendarSave = "Save", otherTime = "11:00")
        val scripts = Catalogue.ALL.mapNotNull { it.dryRun }.flatMap { listOf(it.script) + it.restarts + it.fixtures.values.flatten() }.toSet()
        val blind = scripts.filter { script ->
            val replies = Json.parseToJsonElement(values.fill(ScriptInstaller.resource(script), json = true)).jsonArray.map { it.jsonObject }
            var run = 0
            replies.any { reply ->
                val plainWait = reply["tool"]?.jsonPrimitive?.content == "wait" && "untilShown" !in reply
                run = if (plainWait) run + 1 else 0
                run >= STUCK_STEPS
            }
        }
        assertEquals(emptyList<String>(), blind.sorted())
    }

    @Test
    fun aRehearsalWithStepsChecksOnlyWhatItsStepsMake() {
        for (task in Catalogue.ALL) {
            if (task.rehearsal is Rehearsal.Steps) assertTrue(task.name, task.check.none { it.needsTask })
        }
    }

    @Test
    fun theDevicesAndTheKnownGapsAreTheDesigns() {
        fun devices(name: String) = Catalogue.find(name)!!.devices
        assertEquals(setOf(DeviceKind.A71), devices("telegram-late"))
        assertEquals(setOf(DeviceKind.A71), devices("telegram-photos"))
        assertEquals(setOf(DeviceKind.A71), devices("waze-home"))
        assertEquals(setOf(DeviceKind.EMULATOR), devices("hotspot"))
        assertEquals(setOf(DeviceKind.EMULATOR, DeviceKind.A71), devices("firefox-wiki"))
        assertEquals(setOf(DeviceKind.EMULATOR, DeviceKind.A71), devices("read-email"))
        assertTrue(Catalogue.ALL.filter { it.kind == TaskKind.STAND_IN }.all { it.devices == setOf(DeviceKind.EMULATOR) })
        assertEquals(listOf("email-self", "telegram-photos", "stand-in-messenger-photos"), Catalogue.ALL.filter { it.gap != null }.map { it.name })
        assertTrue(Catalogue.ALL.filter { it.gap != null }.all { it.runsAtMost == 1 && it.verdict == VerdictRule.KnownGap })
        // Typing a text before the send asks first in Standard mode, so the Telegram tasks and their stand-ins confirm both, and no task confirms a call.
        for (name in listOf("telegram-late", "telegram-photos", "stand-in-messenger-late", "stand-in-messenger-photos")) {
            assertEquals(name, setOf("typing_screen_text", "sending"), Catalogue.find(name)!!.answers.confirm)
        }
        assertTrue(Catalogue.ALL.none { "calls" in it.answers.confirm })
    }

    // Design 15.3 of sub-project 7 and the main spec's 16.5: the multi-turn tasks run apart from the suite, live on the
    // devices that they name, and with their scripts on kestrel-api37 only.
    @Test
    fun theMultiTurnTasksRunApartFromTheSuite() {
        assertTrue(listOf(true, false).all { live -> Catalogue.suite(DeviceKind.EMULATOR, live).none { it.kind == TaskKind.CONVERSATION } })
        val alarms = listOf("alarm-date", "list-alarms")
        val waits = listOf("wait-seconds", "wait-until", "wait-short", "wait-passed", "wait-too-long", "wait-message", "wait-download", "wait-whenever", "wait-screen")
        val more = listOf("remember-how", "recall-station", "correct-before-send")
        assertEquals(listOf("followup-settings", "quiet-time-ends", "search-past", "continue-past", "meetings-alarms") + alarms + waits + more, Catalogue.multiTurn(DeviceKind.EMULATOR, live = true).map { it.name })
        assertEquals(listOf("followup-settings", "quiet-time-ends", "typed-contact-then-message", "meetings-alarms") + alarms, Catalogue.multiTurn(DeviceKind.A71, live = true).map { it.name })
        // The tasks that need the scripted model's timing and costs run only without a model.
        val scripted = listOf("steer-while-running", "limit-continue", "interrupt-continue", "resume-after-death")
        assertEquals(
            listOf("followup-settings", "quiet-time-ends", "stand-in-typed-contact-then-message", "search-past", "continue-past") + scripted + "meetings-alarms" + alarms + waits + more,
            Catalogue.multiTurn(DeviceKind.EMULATOR, live = false).map { it.name },
        )
        assertEquals(listOf("meetings-alarms") + alarms, Catalogue.multiTurn(DeviceKind.A71, live = false).map { it.name })
        assertEquals(listOf("stand-in-typed-contact-then-message") + scripted, Catalogue.ALL.filter { !it.runsLive }.map { it.name })
    }

    @Test
    fun theSuitesAreTheSuiteAndD3TasksLiveAndTheScriptsAndStandInsWithoutAModel() {
        val suite = (SettingsTasks.ALL + ClockTasks.ALL + PeopleTasks.ALL + MessageTasks.ALL + AppTasks.ALL).map { it.name }
        // Design D8: kestrel-api37 runs 26 tasks live and the A71 27; email-self is a known gap on both, and telegram-photos on the A71.
        assertEquals(23, suite.size)
        assertEquals(26, Catalogue.suite(DeviceKind.EMULATOR, live = true).size)
        assertEquals(27, Catalogue.suite(DeviceKind.A71, live = true).size)
        assertEquals(suite + listOf("hotspot", "firefox-wiki", "read-email"), Catalogue.suite(DeviceKind.EMULATOR, live = true).map { it.name })
        assertEquals(suite - "sms-read" + listOf("telegram-late", "waze-home", "firefox-wiki", "telegram-photos", "read-email"), Catalogue.suite(DeviceKind.A71, live = true).map { it.name })
        assertEquals(
            suite + listOf("stand-in-messenger-late", "stand-in-messenger-late-reworded", "stand-in-messenger-photos", "stand-in-hotspot", "stand-in-firefox", "stand-in-read"),
            Catalogue.suite(DeviceKind.EMULATOR, live = false).map { it.name },
        )
        assertEquals(listOf("alarm"), Catalogue.suite(DeviceKind.A71, live = false).map { it.name })
    }

    private companion object {
        // `Escalation.STUCK_STEPS` of `:core:agent`, which this module does not depend on.
        const val STUCK_STEPS = 3
    }
}
