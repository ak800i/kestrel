package dev.kestrel.agent

import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.Apk
import dev.kestrel.agent.port.ApkLookup
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.InstalledApp
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.Part
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every tool whose effect stays and is no tap on the screen (spec 11.8 and 14.5): a task can finish by citing its step, the
 * audit reads what was done, the report names it, and a stop in the middle never says that nothing changed. A new tool
 * belongs in [KINDS], and one that changes or opens something in [cases] too.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LastingChangesTest {
    private enum class Kind {
        /** Kestrel's own code changes something that stays. */
        CHANGES,

        /** It opens an app's own screen with something prepared, or the route or the file that the app then uses. */
        OPENS,

        /** It keeps the owner's time, which changes nothing. */
        WAITS,

        /** It acts through the screen, whose newest observation proves it. */
        SCREEN,

        /** It only reads, plans, talks or ends the task. */
        NO_EFFECT,
    }

    /** One call of a tool that works: what its [ledger] line and the audit's evidence [shown] must hold. */
    private class Case(val arguments: List<Pair<String, Any>>, val ledger: String?, val shown: String, val setup: Harness.() -> Unit = {})

    private val file = FileItem("f1", "Download/report.pdf", isFolder = false, size = 1_200_000, modified = 1)

    private fun opens(tool: String, intent: IntentSpec): Harness.() -> Unit = { data.answer(tool, DataResult.Opens(intent, "Kestrel did $tool.", front = false)) }

    private fun ok(tool: String, line: String, vararg fields: DataField): Harness.() -> Unit = { data.answer(tool, DataResult.Ok(listOf(DataLine(line, fields.toList())))) }

    private val cases: Map<String, Case> = mapOf(
        Tools.MEMORY to Case(listOf("action" to "add", "entry" to "The lamp has a blue mode."), "saved a note to your memory", "The lamp has a blue mode.") { owner.answers += Answer.Yes },
        Tools.SET_ALARM to Case(listOf("hour" to 7, "minute" to 30), "set an alarm for 07:30", "07:30", opens("set_alarm", IntentSpec("android.intent.action.SET_ALARM", packageName = "com.example.clock"))),
        Tools.SET_TIMER to Case(listOf("seconds" to 300), "asked the clock to set a timer", "set_timer 300 s") {
            opens("set_timer", IntentSpec("android.intent.action.SET_TIMER", packageName = "com.example.clock"))(this)
            runningTimer(300)
        },
        Tools.MEDIA_CONTROL to Case(listOf("action" to "pause"), "pressed pause", "media_control pause", ok("media_control", "sent pause")),
        Tools.ADD_CONTACT to Case(listOf("name" to "Vera Testova", "number" to "+1 202 555 0143"), "added the contact Vera Testova", "Vera Testova", ok("add_contact", "added", DataField("name", "Vera Testova"))),
        Tools.DELETE_CONTACT to Case(listOf("contact" to 1), "deleted Vera Testova", "delete_contact contact 1", ok("delete_contact", "deleted the contact")),
        Tools.MOVE_FILE to Case(listOf("file" to "f1", "folder" to "Documents/Bills"), "moved report.pdf to Documents/Bills", "move_file f1", { data.files.items["f1"] = file }),
        Tools.DELETE_FILE to Case(listOf("file" to "f1"), "deleted report.pdf from Download", "delete_file f1", { data.files.items["f1"] = file }),
        Tools.SHARE_MEDIA to Case(listOf("app" to "telegram", "items" to listOf("m1")), "opened the share screen with 1 items", "share_media", opens("share_media", IntentSpec("android.intent.action.SEND", packageName = "org.telegram.messenger"))),
        Tools.CREATE_EVENT to Case(listOf("title" to "Dentist", "start" to "2026-11-21T09:00"), "opened a new calendar event", "Dentist", opens("create_event", IntentSpec("android.intent.action.INSERT", packageName = "com.example.calendar"))),
        Tools.COMPOSE_SMS to Case(listOf("number" to "+1 202 555 0143", "text" to "On my way"), "opened a new SMS", "compose_sms", opens("compose_sms", IntentSpec("android.intent.action.SENDTO", packageName = "com.example.sms"))),
        Tools.NAVIGATE to Case(listOf("app" to "waze", "to" to "Fixture Street 7"), "opened the route in Waze", "navigate waze", opens("navigate", IntentSpec(IntentSpec.VIEW, "waze://?q=x", packageName = "com.waze"))),
        Tools.OPEN_FILE to Case(listOf("file" to "f1"), "opened report.pdf", "Kestrel opened the file.") {
            data.files.items["f1"] = file
            screen.resolver = { it.packageName ?: "org.mozilla.firefox" }
        },
        Tools.INSTALL_APK to Case(listOf("file" to "f1"), "the owner installed Shopping 2.3", "the app is installed") { installer() },
        Tools.WAIT_FOR_TIME to Case(listOf("seconds" to 5), null, "go on now"),
    )

    private fun Harness.installer() {
        val installer = "com.google.android.packageinstaller"
        data.files.items["f1"] = FileItem("f1", "Download/shopping-2.3.apk", isFolder = false, size = 18_000_000, modified = 1)
        data.files.apk = ApkLookup.Found(Apk("Shopping", "com.example.shopping", "2.3", 23, null, IntentSpec(IntentSpec.VIEW, "content://dev.kestrel.files/a.apk", ownFile = true)))
        data.files.installedLater = InstalledApp("2.3", 23, updated = 2)
        screen.installed += installer
        screen.resolver = { it.packageName }
        screen.onOpen(ScreenBuilder.screen(installer) { button("Install", top = 1300) })
        owner.handOverEnds += HandOverEnd.DONE_BY_ITSELF
    }

    private fun harness(tool: String, vararg then: JsonObject): Harness {
        val case = cases.getValue(tool)
        val find = call("find_contact", null, null, null, "name" to "Vera").takeIf { tool == Tools.DELETE_CONTACT }
        val replies = listOfNotNull(find, call(tool, null, null, null, *case.arguments.toTypedArray())) + then
        return Harness(Screens.chats(), replies, AgentSettings(safety = SafetySettings(testMode = false), datamarking = false, allFiles = true)).apply {
            screen.resolver = { it.packageName }
            data.answer("find_contact", DataResult.Ok(listOf(DataLine("contact 1", listOf(DataField("name", "Vera Testova")), ref = "7"))))
            repeat(3) { owner.confirms += ConfirmEnd.YES }
            case.setup(this)
        }
    }

    private fun step(tool: String) = if (tool == Tools.DELETE_CONTACT) 2 else 1

    private fun finish(tool: String) = call("finish", null, null, null, "summary" to "Done.", "evidence" to listOf(mapOf("step" to step(tool))))

    private val stop = call("fail", null, null, null, "reason" to "Stop.")

    private val lasting = KINDS.filterValues { it == Kind.CHANGES || it == Kind.OPENS }.keys

    @Test
    fun aCorrectionDuringAFileDeletionQuestionWithdrawsTheWrite() = runTest {
        val harness = harness(Tools.DELETE_FILE, stop)
        harness.owner.onConfirm = { harness.goal.steering += Steer("Keep it", SteerChannel.TYPED) }

        val report = harness.run("Delete the report")

        assertEquals(0, harness.data.files.calls.count { it.startsWith("delete") })
        assertTrue(!report.acted && report.ledger.isEmpty())
        assertTrue(harness.lastRequestText().contains("Keep it"))
    }

    @Test
    fun everyToolIsClassifiedAndEachOneWithAnEffectIsTried() {
        assertEquals(Tools.offered(Capabilities.ALL).map { it.name }.toSet(), KINDS.keys)
        assertEquals(lasting + Tools.WAIT_FOR_TIME, cases.keys)
        assertEquals(KINDS.filterValues { it == Kind.CHANGES }.keys, Tools.LASTING)
    }

    @Test
    fun aTaskFinishesByCitingTheStepAndTheAuditReadsWhatWasDone() = runTest {
        val wrong = cases.mapNotNull { (tool, case) ->
            val harness = harness(tool, finish(tool), stop)
            val report = harness.run("Do it")
            val audit = harness.model.audits.lastOrNull()?.messages?.filterIsInstance<ChatMessage.User>()?.single()?.parts?.filterIsInstance<Part.Text>()?.single()?.text.orEmpty()
            tool.takeIf { report.end != EndReason.FINISHED || case.shown !in audit }
        }

        assertEquals("tools whose step proves nothing", emptyList<String>(), wrong)
    }

    @Test
    fun theReportOfATaskThatFailsAfterwardsNamesTheChange() = runTest {
        val wrong = lasting.filter { tool ->
            val report = harness(tool, stop).run("Do it")
            cases.getValue(tool).ledger !in report.ledger || !report.acted
        }

        assertEquals("tools that the report leaves out", emptyList<String>(), wrong)
        assertEquals(Ledger.NOTHING_CHANGED, harness(Tools.WAIT_FOR_TIME, stop).run("Do it").let { Ledger.sentence(it.ledger) ?: Ledger.nothing(it.acted) })
    }

    // "Stop" can cut the wait for the answer of a phone that has the change already.
    @Test
    fun aStopWhileTheChangeIsMadeNeverSaysThatNothingChanged() = runTest {
        val wrong = lasting.filter { tool ->
            val harness = harness(tool, stop)
            val held = CompletableDeferred<Unit>()
            var reached = false
            suspend fun hold() {
                reached = true
                held.await()
            }
            harness.data.onAnswer = { if (it == tool && tool in Tools.LASTING && harness.data.results.getValue(it).first() is DataResult.Ok) hold() }
            harness.data.files.onChange = { hold() }
            harness.guidance.writes.onApply = { hold() }
            harness.screen.beforeAct = { if (it is ScreenAction.Launch) hold() }
            val run = launch { harness.run("Do it") }
            runCurrent()
            run.cancel(TaskCancellation(EndReason.CANCELLED))
            run.join()
            assertTrue("$tool never came to its change", reached)
            !harness.reports.single().acted
        }

        assertEquals("tools whose stop says that nothing changed", emptyList<String>(), wrong)
    }

    private companion object {
        val KINDS: Map<String, Kind> = mapOf(
            Kind.CHANGES to listOf(Tools.MEMORY, Tools.SET_ALARM, Tools.SET_TIMER, Tools.MEDIA_CONTROL, Tools.ADD_CONTACT, Tools.DELETE_CONTACT, Tools.MOVE_FILE, Tools.DELETE_FILE),
            Kind.OPENS to listOf(Tools.SHARE_MEDIA, Tools.CREATE_EVENT, Tools.COMPOSE_SMS, Tools.NAVIGATE, Tools.OPEN_FILE, Tools.INSTALL_APK),
            Kind.WAITS to listOf(Tools.WAIT_FOR_TIME, Tools.WAIT_FOR_NOTIFICATION, Tools.WAIT_FOR_SCREEN),
            Kind.SCREEN to listOf(
                Tools.TAP, Tools.LONG_PRESS, Tools.TYPE_TEXT, Tools.SCROLL, Tools.SWIPE, Tools.BACK, Tools.HOME, Tools.OPEN_APP, Tools.OPEN_URL, Tools.OPEN_DEEP_LINK,
                Tools.OPEN_SETTINGS, Tools.SET_SLIDER, Tools.REPEAT,
            ),
            Kind.NO_EFFECT to listOf(
                Tools.WAIT, Tools.LOOK_CLOSER, Tools.FIND_CONTACT, Tools.FIND_MEDIA, Tools.LIST_EVENTS, Tools.LIST_NOTIFICATIONS, Tools.LIST_SMS, Tools.LIST_CALLS,
                Tools.GET_LOCATION, Tools.LIST_ALARMS, Tools.ASK_USER, Tools.SAY, Tools.FINISH, Tools.FAIL, Tools.UPDATE_CHECKLIST, Tools.SEARCH_CONVERSATIONS, Tools.SKILL,
                Tools.WEB_SEARCH, Tools.WEB_FETCH, Tools.LIST_FILES, Tools.READ_FILE,
            ),
        ).flatMap { (kind, tools) -> tools.map { it to kind } }.toMap()
    }
}
