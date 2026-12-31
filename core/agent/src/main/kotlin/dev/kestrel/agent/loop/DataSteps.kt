package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataPort
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.NotificationWanted
import dev.kestrel.agent.port.NotificationWatch
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.agent.tools.ActionMapper
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.SharePackages
import dev.kestrel.agent.tools.Tools
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Category
import dev.kestrel.safety.HandOver
import dev.kestrel.safety.HandOverKind
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.SafetyCheck
import dev.kestrel.safety.SafetyRule
import dev.kestrel.safety.ShareCount
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalTime
import java.util.Locale

/**
 * The data tools (design D12): each runs through `DataPort` after the safety check; a missing permission is asked at
 * first use with Kestrel's reason and the tool runs again (spec 11.5, 13.6); notification access is a hand-over of kind
 * `ACCESS` (D9); a tool that opens an app's screen waits until that app is in front (D11). The result's values are
 * redacted with their neighbours and quoted by `DataResultText` (review A3-I1).
 */
internal class DataSteps(private val run: TaskRun) {
    val timers = TimerChecks(run)

    // find_media's items: true for a video. 5B writes each item's fixed text as "<id> · photo · …" or "<id> · video · …".
    private val videos = mutableMapOf<String, Boolean>()

    // find_media's note on partial photo access, which the owner hears once before a share uses the items (D12).
    private var mediaNote: String? = null

    // The newest find_contact's contacts, by their number there, with Kestrel's handles (design D19 of sub-project 6).
    private var found: List<FoundContact> = emptyList()

    // The web pages that the round read, by the address that was asked for and the one that answered: another page of a text
    // is another part of the same one and makes no new request.
    private val texts = mutableMapOf<String?, LongText>()

    // [name] is the phone's, which the owner's confirmation shows; [redacted] is the name as the model saw it (without
    // datamarking's mark and redacted with its line's other values as its neighbours, as `DataResultText` does, but never
    // marked), which the ledger and so the record name (design D13 of sub-project 6).
    private class FoundContact(val ref: String?, val name: String, val redacted: String, val number: String?) {
        override fun toString(): String = "FoundContact(ref=${ref != null}, name=${name.length} chars)"
    }

    // A data tool's app screen that opened: [front] is the app to wait for, when it comes to the front, and [done] the
    // tool's fixed sentence. [restored] says that the tool's own steps have already shown [front] and waited for it, as the
    // clock's tools do when they show the app that was in front again, so no launch is left to wait for.
    private class Opened(val front: String?, val done: String, val restored: Boolean = false)

    suspend fun run(asked: AgentCall): Done {
        val call = resolved(asked)
        var sharePackage: String? = null
        var receivingLabel: String? = null
        if (call is AgentCall.ShareMedia) {
            sharePackage = when (val pick = shareApp(call.app)) {
                is AppPick.One -> pick.app.packageName
                is AppPick.Several -> return Done(call.tool, Outcome.Failed(AppNames.several(pick.candidates, ::quoted)))
                AppPick.None -> return Done(call.tool, Outcome.Failed(AppNames.none(call.app, ::quoted)))
            }
            if (run.settings.closed(sharePackage)) {
                return Done(call.tool, Outcome.Refused("${quoted(run.label(sharePackage) ?: call.app)} is agent-free", SafetyRule.closedApp(sharePackage), sharePackage))
            }
            receivingLabel = run.label(sharePackage)
            mediaNote?.let { note ->
                mediaNote = null
                run.talk.say(note)
            }
            if (call.items.size > MAX_SILENT_SHARE && !run.talk.yes("Share ${call.items.size} items?")) throw Ended(EndReason.DECLINED, RunCourse.OUTSIDE)
        }
        // delete_contact names a contact of the newest find_contact by its number there; its ID stays on the phone.
        val contact = (call as? AgentCall.DeleteContact)?.let { delete ->
            if (found.isEmpty()) return Done(call.tool, Outcome.Failed(ActionMapper.FIND_FIRST))
            found.getOrNull(delete.contact - 1) ?: return Done(call.tool, Outcome.Failed("find_contact's newest result has no contact ${delete.contact}"))
        }
        // web_fetch names a web result of the task by its number there; its address is the web's, never the model's (D55).
        val resultAddress = (call as? AgentCall.WebFetch)?.number?.let { number ->
            run.ports.data.webAddresses[number] ?: return Done(call.tool, Outcome.Failed("no web result of this task has the number $number"), detail = detail(call))
        }
        // The phone's time of the call, which its days and set_alarm's plan are read from, once (plan 9A).
        val now = run.ports.clock.now().toLocalDateTime()
        while (true) {
            if (run.gate()) return run.paused(call.tool)
            val before = run.fresh()
            var proposal = ActionMapper.proposal(call, run.observation.table, run.observation.appLabel, receivingPackage = sharePackage, receivingAppLabel = receivingLabel, resultAddress = resultAddress)
            if (call is AgentCall.ShareMedia) proposal = proposal.copy(shareCount = count(call.items))
            if (contact != null) proposal = proposal.copy(contactName = contact.name, contactNumber = contact.number)
            val go = when (val clearance = run.decide(proposal, before, call.tool, null)) {
                Clearance.Again -> continue
                is Clearance.Stop -> return clearance.done
                is Clearance.Go -> clearance
            }
            val address = (call as? AgentCall.WebFetch)?.let { (resultAddress ?: it.address).substringBefore('#') }
            texts[address]?.let { return page(call, it) }
            val front = ScreenTree.frontWindow(before)?.packageName
            val result = runAllowed(call, front) { made(call) { ActionMapper.runData(call, run.ports.data, now, ::shown, sharePackage, contact?.ref, resultAddress, run::spent) } } ?: return Done(call.tool, Outcome.PermissionRefused)
            if (result is DataResult.Failed) return Done(call.tool, Outcome.Failed(result.reason), detail = detail(call), data = failedLines(result))
            if (result is DataResult.Text) {
                val text = withContext(Dispatchers.Default) { LongText(result, run.redactor, run.quoting) }
                for (at in listOfNotNull(address, run.ports.data.webAddresses[result.header.fixed])) texts[at] = text
                return page(call, text)
            }
            var scheduled: DataResult.Ok? = null
            var stop: String? = null
            // The app's screen that the tool prepared opens only through the launch check (plan 6B-basefix).
            val launched = (result as? DataResult.Opens)?.let { opens ->
                val launch = when (val checked = run.launches.intent(opens.intent)) {
                    is Launches.Launch.Stop -> return Done(call.tool, checked.outcome, detail = detail(call))
                    is Launches.Launch.Go -> checked.launch
                }
                if (call is AgentCall.SetTimer) return timers.start(call, launch)
                // An alarm is set once the clock's list shows none that its intent would take, and moved to its date there; the
                // clock's alarms are read on its list; both show the app in front again afterwards (plan 9A).
                var shown = launch.target.takeIf { opens.front }
                val schedule = AlarmSchedule(run, call.tool, launch.target)
                val clock = when (call) {
                    is AgentCall.SetAlarm -> schedule.set(call, now, launch, front)
                    AgentCall.ListAlarms -> schedule.list(launch, front, now.toLocalDate())
                    else -> null
                }
                when (clock) {
                    is AlarmSchedule.Result.NotSet -> return Done(call.tool, clock.outcome, detail = detail(call))
                    is AlarmSchedule.Result.Set -> {
                        if (call == AgentCall.ListAlarms) run.ports.data.alarmsRead(clock.ok)
                        scheduled = clock.ok
                        stop = clock.stop
                        shown = clock.front ?: shown
                    }
                    null -> {
                        // A refusal, such as the evaluation's clock policy's, names itself (plan 9C, Task 22).
                        val opened = run.acting(changes = true) { run.launches.open(launch) }
                        if (!opened.done) return Done(call.tool, Outcome.Failed(opened.reason ?: NOT_OPENED), detail = detail(call))
                    }
                }
                Opened(shown, opens.done, restored = clock is AlarmSchedule.Result.Set && clock.front != null)
            }
            val ok = scheduled ?: launched?.let { DataResult.Ok(listOf(DataLine(it.done, emptyList()))) } ?: result as DataResult.Ok
            remember(call, ok, asked)
            if (contact != null) deleted(go, contact)
            // A share or a new SMS always starts the share flow, also when Android names no app for it (D14).
            val opens = call is AgentCall.ShareMedia || call is AgentCall.ComposeSms
            val opened = launched?.front
            val after = if (opens || opened != null) {
                if (launched?.restored != true) run.ports.screen.waitForOpened(opened ?: sharePackage, ScreenSteps.FRONT_WAIT_MILLIS, before)
                run.fresh().also { run.safety = SafetyCheck.afterAction(proposal, before, it, run.safety) }
            } else {
                null
            }
            val outcome = if (ok.lines.isEmpty()) Outcome.DataEmpty else Outcome.DataOk(ok.lines.size, stop)
            return Done(
                call.tool, outcome, detail = detail(call), data = DataResultText.of(ok, run.redactor, run.quoting), after = after,
                unchanged = unchanged(call, ok), unconfirmed = stop == AlarmSchedule.UNVERIFIED,
            )
        }
    }

    // Runs [tool], which for a tool that changes something itself ([Tools.LASTING]) acts from its start; one that opens a screen
    // acts only once that screen opens.
    private suspend fun made(call: AgentCall, tool: suspend () -> DataResult?): DataResult? {
        if (call.tool in Tools.WEB) run.steering.check()
        return if (call.tool in Tools.LASTING) run.changing(line = null, { it is DataResult.Ok && !unchanged(call, it) }, tool) else tool()
    }

    // add_contact adds nothing when the contact already has that number, and the report must not say it did.
    private fun unchanged(call: AgentCall, ok: DataResult.Ok): Boolean = call is AgentCall.AddContact && ok.lines.any { it.fixed == DataPort.ADDED_NOTHING }

    // The page of a long text that [call] asks for. Each page is a step of its own, so that `finish` can name it. The
    // redaction of a long text takes up to seconds, so it never runs on the round's own thread.
    private suspend fun page(call: AgentCall, text: LongText): Done {
        val page = withContext(Dispatchers.Default) { text.page((call as? AgentCall.WebFetch)?.page ?: 1, call.tool) }
            ?: return Done(call.tool, Outcome.Failed(text.lastPage), detail = detail(call))
        return Done(call.tool, Outcome.DataOk(1), detail = detail(call), data = page)
    }

    // The items of a failed result that tell the model how to go on, as a result's text; null without any.
    private fun failedLines(result: DataResult.Failed): Redacted? =
        result.lines.takeIf { it.isNotEmpty() }?.let { DataResultText.of(DataResult.Ok(it), run.redactor, run.quoting) }

    // A result line's values as the request would show them now: redacted by a copy of the run's vault, which the trial
    // leaves as it is (plan 9A: list_events' calendar is matched against the calendars' line as the model saw it).
    private fun shown(line: DataLine): List<String> = DataResultText.values(line, Redactor(run.redactor.vault.copy()), run.quoting)

    /** What [watch] gives: a watch, with the name of the app that it looks at, or the step that says why there is none. */
    sealed interface Watching {
        class Began(val watch: NotificationWatch, val app: String?) : Watching

        class Not(val done: Done) : Watching
    }

    /** Begins to watch for [call]'s notification, by the same safety check and with the same access as `list_notifications`. */
    suspend fun watch(call: AgentCall.WaitForNotification): Watching {
        fun not(outcome: Outcome) = Watching.Not(Done(call.tool, outcome))
        val app = call.app?.let { name ->
            when (val pick = AppNames.resolve(name, run.ports.apps.launcherApps())) {
                is AppPick.One -> pick.app
                is AppPick.Several -> return not(Outcome.Failed(AppNames.several(pick.candidates, ::quoted)))
                AppPick.None -> return not(Outcome.Failed(AppNames.none(name, ::quoted)))
            }
        }
        if (app != null && run.settings.closed(app.packageName)) return not(Outcome.Refused("${quoted(app.label)} is agent-free", SafetyRule.closedApp(app.packageName), app.packageName))
        // "When mom writes": the memory's name for her comes first, as in find_contact.
        val wanted = NotificationWanted(app?.packageName, call.from?.let { run.memory.alias(it) ?: it }, call.words)
        while (true) {
            if (run.gate()) return Watching.Not(run.paused(call.tool))
            val before = run.fresh()
            when (val clearance = run.decide(ActionMapper.proposal(call, run.observation.table, run.observation.appLabel), before, call.tool, null)) {
                Clearance.Again -> continue
                is Clearance.Stop -> return Watching.Not(clearance.done)
                is Clearance.Go -> Unit
            }
            return when (val result = runAllowed(call, ScreenTree.frontWindow(before)?.packageName) { run.ports.data.watchNotifications(wanted) }) {
                is DataResult.Watches -> Watching.Began(result.watch, app?.label)
                is DataResult.Failed -> not(Outcome.Failed(result.reason))
                else -> not(Outcome.PermissionRefused)
            }
        }
    }

    // Runs [call]'s [tool]; asks for a missing permission or access once and runs it again. Null: the owner refused (D12).
    private suspend fun runAllowed(call: AgentCall, front: String?, tool: suspend () -> DataResult?): DataResult? {
        val first = tool() ?: return DataResult.Failed(NOT_DATA)
        when (first) {
            is DataResult.NeedsPermission -> {
                val end = run.waitForOwner { run.ports.owner.askPermission(first.permissions, why(call)) }
                if (end == PermissionEnd.REFUSED) return null
            }
            is DataResult.NeedsAccess -> run.handOverOnly(HandOver.of(HandOverKind.ACCESS))
            else -> return first
        }
        // Back to the task's app before the tool runs again (D12, D15).
        if (front != null) run.launches.returnTo(front)
        val again = tool() ?: return DataResult.Failed(NOT_DATA)
        return when (again) {
            is DataResult.NeedsPermission -> null
            is DataResult.NeedsAccess -> DataResult.Failed(NO_ACCESS)
            else -> again
        }
    }

    // The app that `share_media`'s [app] names: a known messenger's first installed package ([SharePackages]), else the one
    // rule that names an installed app ([AppNames], spec 11.4).
    private suspend fun shareApp(app: String): AppPick {
        val apps = run.ports.apps.launcherApps()
        val known = SharePackages.of(app)
        if (known.isEmpty()) return AppNames.resolve(app, apps)
        return known.firstNotNullOfOrNull { packageName -> apps.firstOrNull { it.packageName == packageName } }?.let { AppPick.One(it) } ?: AppPick.None
    }

    // Memory's aliases come first (D12, D22): "mom = contact Mama" before `find_contact`, "home = …" before `navigate`.
    // A routine's step names an alias only by its own words, because no model reads what a likeness found.
    private fun resolved(call: AgentCall): AgentCall = when (call) {
        is AgentCall.FindContact -> run.memory.alias(call.name, exact = run.replaying)?.let { call.copy(name = it) } ?: call
        is AgentCall.Navigate -> run.memory.alias(call.to, exact = run.replaying)?.let { call.copy(to = it) } ?: call
        else -> call
    }

    // What the task learns from a result: the contacts that it found (D32 item 44), for the model's query as it [asked] it,
    // before an alias resolved it (spec 22.8.1; plan 8H: a memory proposal may name the contacts found for his words), and
    // find_media's kinds per item.
    private suspend fun remember(call: AgentCall, ok: DataResult.Ok, asked: AgentCall) {
        if (call is AgentCall.FindContact) {
            val names = ok.lines.flatMap { line -> line.fields.filter { it.name == NAME_FIELD }.map { it.value } }
            if (names.isNotEmpty()) run.remembering { run.ports.contacts.add(names) }
            if (asked is AgentCall.FindContact) run.found(asked.name, names)
            found = ok.lines.map { line ->
                val name = line.fields.indexOfFirst { it.name == NAME_FIELD }.takeIf { it >= 0 }
                FoundContact(
                    line.ref,
                    name?.let { line.fields[it].value }.orEmpty(),
                    name?.let { DataResultText.value(line, it, run.redactor, run.quoting) }.orEmpty(),
                    line.fields.firstOrNull { it.name == PHONE_FIELD }?.value?.substringBefore(" ("),
                )
            }
        }
        if (call is AgentCall.FindMedia) {
            mediaNote = ok.note
            for (line in ok.lines) {
                val id = line.fixed.substringBefore(' ').trim()
                videos[id] = "video" in Normalizer.words(line.fixed)
            }
        }
    }

    // A contact that delete_contact deleted counts as a delete on the screen does (design D19 of sub-project 6): after the
    // owner's yes as a confirmed delete, which the report names; without one, only in Full-auto, as an unconfirmed one.
    private fun deleted(go: Clearance.Go, contact: FoundContact) {
        val yes = go.confirmation
        if (yes != null) {
            run.sends.sent(yes, share = false, items = 0, covered = false)
            return
        }
        if (go.category == Category.DELETING) run.unconfirmed++
        run.ledger.add("deleted ${contact.redacted}")
    }

    private fun count(items: List<String>): ShareCount {
        val video = items.count { videos[it] == true }
        return ShareCount(photos = items.size - video, videos = video)
    }

    /** The short argument text of a data step, which its result line and summary name (D6); already redacted. */
    private fun detail(call: AgentCall): String? = when (call) {
        is AgentCall.FindContact -> run.redactor.redact(call.name)
        is AgentCall.AddContact -> run.redactor.redact(call.name)
        is AgentCall.DeleteContact -> "contact ${call.contact}"
        is AgentCall.FindMedia -> listOfNotNull(call.day, call.until?.let { "to $it" }).joinToString(" ") + ", " + call.kinds.name.lowercase(Locale.ROOT)
        is AgentCall.ShareMedia -> "${call.items.size} items"
        is AgentCall.ListEvents -> listOfNotNull("${call.from} to ${call.to}", call.calendar?.let { run.redactor.redact(it) }, "page ${call.page}".takeIf { call.page != 1 }).joinToString(", ")
        is AgentCall.CreateEvent -> run.redactor.redact(call.title)
        is AgentCall.SetAlarm -> "%02d:%02d".format(Locale.ROOT, call.hour, call.minute)
        is AgentCall.SetTimer -> "${call.seconds} s"
        is AgentCall.ListSms -> call.from?.let { run.redactor.redact(it) }
        is AgentCall.MediaControl -> call.action.name.lowercase(Locale.ROOT)
        is AgentCall.Navigate -> call.app.name.lowercase(Locale.ROOT)
        is AgentCall.WebSearch -> run.redactor.redact(call.query)
        is AgentCall.WebFetch -> listOfNotNull(run.redactor.redact(call.address), "page ${call.page}".takeIf { call.page != 1 }).joinToString(", ")
        else -> null
    }

    /** The ledger's line for a data step that changed something the owner can see (D24). */
    fun ledgerLine(done: Done): String? {
        if ((done.outcome !is Outcome.DataOk && done.outcome != Outcome.DataEmpty) || done.unchanged) return null
        return when (done.tool) {
            Tools.SHARE_MEDIA -> "opened the share screen with ${done.detail}"
            Tools.COMPOSE_SMS -> "opened a new SMS"
            Tools.NAVIGATE -> "opened the route in ${if (done.detail == "waze") "Waze" else "Google Maps"}"
            Tools.CREATE_EVENT -> "opened a new calendar event"
            Tools.ADD_CONTACT -> "added the contact ${done.detail}"
            Tools.SET_ALARM -> done.detail?.let { run.ports.clock.form.time(LocalTime.parse(it)) }
                ?.let { if (done.unconfirmed) "tried to set an alarm for $it, but I couldn't check it" else "set an alarm for $it" }
            Tools.MEDIA_CONTROL -> "pressed ${done.detail}"
            else -> null
        }
    }

    private fun why(call: AgentCall): String = when (call) {
        is AgentCall.FindContact -> "To find a contact, Kestrel needs access to your contacts."
        is AgentCall.AddContact, is AgentCall.DeleteContact -> "To add or delete a contact, Kestrel needs access to your contacts."
        is AgentCall.FindMedia, is AgentCall.ShareMedia -> "To find your photos and videos, Kestrel needs access to them."
        is AgentCall.ListEvents -> "To read your calendar, Kestrel needs access to it."
        is AgentCall.ListSms -> "To read your messages, Kestrel needs access to your SMS."
        is AgentCall.ListCalls -> "To read your call history, Kestrel needs access to it."
        is AgentCall.GetLocation -> "To find where you are, Kestrel needs access to your location."
        else -> "Kestrel needs a permission for this step."
    }

    private fun quoted(text: String): String = run.quoted(text)

    override fun toString(): String = "DataSteps(items=${videos.size})"

    companion object {
        const val MAX_SILENT_SHARE = 10

        /** The field of a `find_contact` line that holds the contact's name (5B's contract). */
        const val NAME_FIELD = "name"

        /** The field of a `find_contact` line that holds a number with its kind, as "+1 202 555 0143 (mobile)". */
        const val PHONE_FIELD = "phone"
        private const val NOT_DATA = "this is not a data tool"
        const val NOT_OPENED = "the app did not open"
        private const val NO_ACCESS = "Kestrel still has no notification access"
    }
}
