package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.observe.ScrollDirections
import dev.kestrel.agent.observe.TableEntry
import dev.kestrel.agent.port.Capture
import dev.kestrel.agent.port.CaptureTarget
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.tools.ActionMapper
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Browser
import dev.kestrel.safety.ActionKind
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Category
import dev.kestrel.safety.Confirmation
import dev.kestrel.safety.Decision
import dev.kestrel.safety.HandOver
import dev.kestrel.safety.HandOverKind
import dev.kestrel.safety.Placeholders
import dev.kestrel.safety.Proposal
import dev.kestrel.safety.SafetyCheck
import dev.kestrel.safety.SafetyRule
import dev.kestrel.safety.SendCheck
import dev.kestrel.safety.SendCheckResult
import dev.kestrel.safety.ShareFlow
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The screen tools (design D3, D10, D11, D13 and D14; D32 items 12, 27 and 29): every action on an element reads a fresh
 * snapshot, checks the element against what the observation showed, passes the safety check, and after the owner's yes
 * reads the screen again and presses only when the whole safety check, run again on it, asks the same question.
 */
internal class ScreenSteps(private val run: TaskRun) {
    // Whether the last open() sent its link, which the Firefox retry needs (a pause, a refusal or a hand-over sends none).
    private var sentLink = false

    /**
     * One action on an element. [still], when a caller gives it, is a check that the screen must pass on the fresh snapshot
     * before the action, again after the owner's yes, and at the press itself, as `repeat` checks that a row's control still
     * belongs to the row that the loop chose and that a delete's scope is still that row (plan 9B, A79).
     */
    suspend fun element(call: AgentCall, still: ((ScreenSnapshot) -> Boolean)? = null): Done {
        val table = run.observation.table
        val entry = when (call) {
            is AgentCall.Tap -> table.entry(call.target)
            is AgentCall.LongPress -> table.entry(call.target)
            is AgentCall.TypeText -> table.entry(call.target)
            is AgentCall.Scroll -> call.target?.let(table::entry)
            is AgentCall.Swipe -> call.target?.let(table::entry)
            is AgentCall.SetSlider -> table.entry(call.target)
            else -> null
        }
        while (true) {
            if (run.gate()) return paused(call.tool, entry)
            val before = run.fresh()
            if (entry != null && !entry.ocr && !fits(entry, before)) return Done(call.tool, Outcome.Failed(CHANGED_BEFORE), entry, after = before)
            if (still?.invoke(before) == false) return Done(call.tool, Outcome.Failed(CHANGED_BEFORE), entry, after = before)
            if (call is AgentCall.Swipe) {
                ActionMapper.swipeRefusal(call, table, before)?.let { return Done(call.tool, Outcome.Refused(it, rule = null), entry, after = before) }
            }
            val proposal = ActionMapper.proposal(call, table, run.observation.appLabel)
            sendCheck(proposal, before, call.tool, entry)?.let { return it }
            when (val clearance = run.decide(proposal, before, call.tool, entry)) {
                Clearance.Again -> continue
                is Clearance.Stop -> return clearance.done
                is Clearance.Go -> {
                    val yes = clearance.confirmation ?: return perform(call, entry, proposal, before, clearance.category, confirmed = false, still = still)
                    return afterYes(call, entry, proposal, yes, clearance.category, clearance.covered, still)
                }
            }
        }
    }

    // After the yes (D14): the card has gone; the screen is read again, and the whole safety check runs on it again. Only
    // the same question on the fresh screen (the same recipients, app, content and target, also the element under a
    // point) lets the press run; a block that only test mode made ends the task. A tap on an OCR line also needs its row
    // to be the confirmed one ([pointChecked]).
    private suspend fun afterYes(
        call: AgentCall,
        entry: TableEntry?,
        proposal: Proposal,
        yes: Confirmation,
        category: Category,
        covered: Boolean,
        still: ((ScreenSnapshot) -> Boolean)?,
    ): Done {
        var fresh = run.fresh()
        if (!confirmedOn(fresh, proposal, yes, entry) || still?.invoke(fresh) == false) return changedAfter(call, entry, fresh)
        if (entry != null && entry.ocr) {
            when (val point = pointChecked(entry, proposal, yes, fresh)) {
                is PointCheck.Press -> fresh = point.screen
                is PointCheck.Changed -> return changedAfter(call, entry, point.screen)
                is PointCheck.Owner -> {
                    run.sends.forgetConfirmedFlow()
                    return run.handOver(point.handOver, call.tool, category = null, rule = point.rule)
                }
            }
        }
        sendCheck(proposal, fresh, call.tool, entry)?.let { return it }
        val flow = run.safety.shareFlow
        val sharing = flow?.takeIf { yes.category == Category.SENDING }
        // The share counts as tried from the moment the tap worked, so that a cancel while Kestrel waits for its chat still
        // reports it, never "I didn't change anything" (D24).
        val done = perform(call, entry, proposal, fresh, category, confirmed = true, shareFlow = sharing, still = still) {
            sharing?.let { run.sends.shareTapped(it, yes, ended = false) }
        }
        when {
            // A slider sends and deletes nothing, whatever its category; its ledger line comes from its own result (D24).
            call is AgentCall.SetSlider -> Unit
            // A press that may not have worked is not a send (D32 item 29): the report never claims it, and the next press
            // of the share flow needs a new yes.
            done.outcome == Outcome.Uncertain -> {
                run.sends.unsure(yes, flow)
                run.sends.forgetConfirmedFlow()
            }
            done.outcome is Outcome.Failed -> Unit
            // A tap that opened an e-mail's compose screen (a share sheet's mail app) sent nothing yet: the e-mail's own
            // Send is asked and counted (D14, D24).
            yes.category == Category.SENDING && !SafetyCheck.showsEmailCompose(fresh) && done.after?.let(SafetyCheck::showsEmailCompose) == true ->
                sharing?.let(run.sends::forgetPendingShare)
            // A share is sent by the tap after which its flow ends, not by a tap that only picks a chat (D14, D24).
            flow != null && yes.category == Category.SENDING -> run.sends.shareTapped(flow, yes, ended = run.safety.shareFlow?.serial != flow.serial)
            else -> run.sends.sent(yes, share = false, items = 0, covered = covered)
        }
        return done
    }

    // The whole safety check asks the same question on [screen], and a tree element still shows what the observation showed.
    private suspend fun confirmedOn(screen: ScreenSnapshot, proposal: Proposal, yes: Confirmation, entry: TableEntry?): Boolean {
        val again = run.assessment(proposal, screen)
        val decision = again.decision
        if (decision is Decision.Block && again.beforeTestMode !is Decision.Block) throw Ended(EndReason.TEST_MODE, RunCourse.OUTSIDE, detail = decision.reason)
        return decision is Decision.Confirm && decision.confirmation.sameAs(yes) && (entry == null || entry.ocr || fits(entry, screen))
    }

    private fun changedAfter(call: AgentCall, entry: TableEntry?, screen: ScreenSnapshot): Done {
        run.sends.forgetConfirmedFlow()
        return Done(call.tool, Outcome.CheckFailed(CHANGED_AFTER), entry, after = screen)
    }

    private sealed interface PointCheck {
        class Press(val screen: ScreenSnapshot) : PointCheck
        class Changed(val screen: ScreenSnapshot) : PointCheck
        class Owner(val handOver: HandOver, val rule: SafetyRule) : PointCheck
    }

    // A point has no key of its own, and list rows share their view IDs, so a list that moved under the point can keep
    // the key and bounds of the element there, also of a row's own "Delete" control (D14, D20). So the press needs its whole
    // row: the band of the tapped line, as wide as the point's window and one line's height above and below it. When the
    // line lies in a scrollable list, the band keeps only the list's part and the lines that move with its rows, because a
    // line that stays in place, such as a floating button's, can neither tell rows apart nor show that they moved. Rows that
    // look alike, a front app that is agent-free and a Play services window hand the press to the owner, because no
    // screenshot may or can tell the rows apart (D15, D16, D20). Otherwise OCR reads the band again, and every line that
    // the observation showed in it must still be there, with the same text at the same place; then the screen is read
    // once more, and the window and the element under the point must be as before, so that nothing came over the point
    // during the OCR. A capture or an OCR pass that fails counts as a change.
    private suspend fun pointChecked(entry: TableEntry, proposal: Proposal, yes: Confirmation, before: ScreenSnapshot): PointCheck {
        val x = entry.bounds.centerX
        val y = entry.bounds.centerY
        val window = windowAt(before, x, y) ?: return PointCheck.Changed(before)
        if (!run.frontCheck.capturable(before)) {
            val playServices = before.windows.any { it.packageName == AgentFreeApps.PLAY_SERVICES }
            return if (playServices) {
                PointCheck.Owner(HandOver.of(HandOverKind.PLAY_SERVICES), SafetyRule.PLAY_SERVICES)
            } else {
                PointCheck.Owner(HandOver(HandOverKind.RECIPIENT, PRESS_YOURSELF), SafetyRule.AGENT_FREE)
            }
        }
        val margin = entry.bounds.height
        val list = rowsList(entry)
        val band = IntRect(window.bounds.left, entry.bounds.top - margin, window.bounds.right, entry.bounds.bottom + margin)
            .intersect(window.bounds)?.let { if (list == null) it else it.intersect(run.snapshot.elements[list].bounds) }
            ?: return PointCheck.Changed(before)
        val lines = run.observation.table.entries.filter {
            it.windowId == entry.windowId && !it.label.isNullOrBlank() && holdsCentre(band, it.bounds) && (list == null || movesWith(it, list))
        }
        if (looksAlike(entry, lines)) return PointCheck.Owner(HandOver(HandOverKind.RECIPIENT, PRESS_YOURSELF), SafetyRule.RECIPIENT)
        if (!lines.filter { !it.ocr }.all { stillShown(it, before) }) return PointCheck.Changed(before)
        val front = CaptureTarget.of(before) ?: return PointCheck.Changed(before)
        val capture = run.frontCheck.capture(front) as? Capture.Captured ?: return PointCheck.Changed(before)
        val exclude = before.elements.filter { it.password || it.dataSensitive }.map { it.bounds }
        val read = capture.image.use { run.ports.eyes.read(capture, listOf(band), exclude) } ?: return PointCheck.Changed(before)
        val same = lines.filter { it.ocr }.all { line -> read.any { it.text.trim() == line.label?.trim() && near(it.bounds, line.bounds, 0, 0) } }
        val now = run.fresh()
        if (!same) return PointCheck.Changed(now)
        val sameWindow = windowAt(now, x, y)?.let { it.id == window.id && it.bounds == window.bounds } == true
        if (!sameWindow || !confirmedOn(now, proposal, yes, entry) || !lines.filter { !it.ocr }.all { stillShown(it, now) }) return PointCheck.Changed(now)
        return PointCheck.Press(now)
    }

    // Another line with the tapped line's text whose row, moved onto the tapped one, shows every line of the band with the
    // same text at the same place, such as a "Delete" in every row of identical rows: no OCR pass can tell them apart.
    private fun looksAlike(entry: TableEntry, lines: List<TableEntry>): Boolean {
        val entries = run.observation.table.entries
        return entries.any { other ->
            val dx = other.bounds.centerX - entry.bounds.centerX
            val dy = other.bounds.centerY - entry.bounds.centerY
            other !== entry && other.windowId == entry.windowId && other.label?.trim() == entry.label?.trim() && !near(other.bounds, entry.bounds, 0, 0) &&
                lines.all { line -> entries.any { it.label?.trim() == line.label?.trim() && near(it.bounds, line.bounds, dx, dy) } }
        }
    }

    // A tree line of the band: the same element at the same place.
    private fun stillShown(line: TableEntry, screen: ScreenSnapshot): Boolean {
        val element = line.key?.let(screen::element) ?: return false
        return fits(line, screen) && near(element.bounds, line.bounds, 0, 0)
    }

    // The index, in the observation's snapshot, of the list whose rows hold the tapped line: of the scrollable elements of
    // the point's window that hold the point, the innermost vertical list, else the innermost one. Null when there is none
    // or when the line does not move with its rows, such as a floating button's text over the list.
    private fun rowsList(entry: TableEntry): Int? {
        val elements = run.snapshot.elements
        val point = IntRect(entry.bounds.centerX, entry.bounds.centerY, entry.bounds.centerX + 1, entry.bounds.centerY + 1)
        val lists = elements.indices.filter { elements[it].scrollable && elements[it].windowId == entry.windowId && holdsCentre(elements[it].bounds, point) }
        val list = lists.filter { ScreenTree.isVerticalList(elements[it]) }.ifEmpty { lists }.minByOrNull { area(elements[it].bounds) } ?: return null
        return list.takeIf { movesWith(entry, it) }
    }

    // Whether [line] moves with the rows of [list]. A tree line must be the list or lie inside it in the tree. An OCR line
    // must lie inside the list's bounds, and the smallest element that holds it must not be one outside the list, such as
    // a floating button or a toolbar drawn over it.
    private fun movesWith(line: TableEntry, list: Int): Boolean {
        val snapshot = run.snapshot
        val elements = snapshot.elements
        fun inList(index: Int) = index == list || list in ScreenTree.ancestors(snapshot, index)
        if (!line.ocr) {
            val index = line.key?.let { key -> elements.indexOfFirst { it.key == key } }?.takeIf { it >= 0 } ?: return true
            return inList(index)
        }
        if (!holdsCentre(elements[list].bounds, line.bounds)) return false
        val above = ScreenTree.ancestors(snapshot, list).toSet()
        val (inside, outside) = elements.indices
            .filter { elements[it].windowId == line.windowId && it !in above && holdsCentre(elements[it].bounds, line.bounds) }
            .partition(::inList)
        val own = inside.minOfOrNull { area(elements[it].bounds) } ?: return false
        return outside.none { area(elements[it].bounds) < own }
    }

    private fun area(bounds: IntRect): Long = bounds.width.toLong() * bounds.height

    // [bounds] lies at [shown] moved by ([dx], [dy]), within half of [shown]'s height.
    private fun near(bounds: IntRect, shown: IntRect, dx: Int, dy: Int): Boolean {
        val slack = maxOf(1, shown.height / 2)
        return abs(bounds.centerX - shown.centerX - dx) <= slack && abs(bounds.centerY - shown.centerY - dy) <= slack
    }

    // The highest window that holds the point, as Android delivers a tap there.
    private fun windowAt(screen: ScreenSnapshot, x: Int, y: Int) =
        screen.windows.filter { holdsCentre(it.bounds, IntRect(x, y, x + 1, y + 1)) }.maxByOrNull { it.layer }

    private fun holdsCentre(area: IntRect, bounds: IntRect): Boolean =
        bounds.centerX >= area.left && bounds.centerX < area.right && bounds.centerY >= area.top && bounds.centerY < area.bottom

    // The check before a send, save, submit or confirm (D14; r61): the typed values must still be in their fields.
    private fun sendCheck(proposal: Proposal, screen: ScreenSnapshot, tool: String, entry: TableEntry?): Done? {
        if (!SendCheck.applies(proposal, screen)) return null
        val result = SendCheck.check(proposal, screen, run.safety) as? SendCheckResult.Failed ?: return null
        val what = if (result.wrongApp) {
            "the share is no longer in the app that it opened"
        } else {
            "the message field shows ${run.quoting.untrusted(result.fieldText, ScreenText.VALUE_LIMIT) { run.redactor.redact(it) }}, not the text that I typed"
        }
        return Done(tool, Outcome.CheckFailed(what), entry, after = screen)
    }

    private suspend fun perform(
        given: AgentCall,
        entry: TableEntry?,
        proposal: Proposal,
        before: ScreenSnapshot,
        category: Category,
        confirmed: Boolean,
        shareFlow: ShareFlow? = null,
        still: ((ScreenSnapshot) -> Boolean)? = null,
        pressed: () -> Unit = {},
    ): Done {
        val field = entry?.key
        // The field's text that this step decides on; the port types nothing into a field with another one ([ScreenAction.SetText]).
        val held = field?.let(before::element)?.text.orEmpty()
        val oneLine = given is AgentCall.TypeText && field != null && OneLineText.hasBreak(given.text) &&
            !run.ports.screen.takesLineBreaks(field, entry.expect)
        val call = if (given is AgentCall.TypeText && oneLine) {
            val text = OneLineText.of(given.text, held, given.at)
                ?: return Done(given.tool, Outcome.Failed(OneLineText.REFUSED), entry, after = run.fresh())
            given.copy(text = text)
        } else {
            given
        }
        val revealed = (call as? AgentCall.TypeText)?.let { typed ->
            // A value of the vault that Kestrel types is named by its kind in every later question (D14, D17).
            Vault.PLACEHOLDER.findAll(typed.text).map { it.value }.distinct().forEach { placeholder ->
                run.vault.valueOf(placeholder)?.let { run.safety = run.safety.withSecret(it, Placeholders.forConfirmation(placeholder)) }
            }
            run.vault.reveal(typed.text)
        }
        val press = ActionMapper.press(category, confirmed)
        val action = ActionMapper.screenAction(call, run.observation.table, revealed, held, press)
            ?: return Done(call.tool, Outcome.Failed(NOTHING_TO_ACT_ON), entry, after = before)
        val requested = if (action is ScreenAction.Scroll) action.copy(measure = run.scrollMeasure) else action
        var outcome = run.acting(changes = call !is AgentCall.Scroll && call !is AgentCall.Back && call !is AgentCall.Home) {
            run.ports.screen.act(guarded(requested, proposal, still))
        }
        if (!confirmed && category in WATCHED) run.unconfirmed++
        if (outcome.done) {
            pressed()
            doing(call) { deed(call, entry, before, category) }
        }
        val key = entry?.key ?: (action as? ScreenAction.Scroll)?.key ?: (action as? ScreenAction.Swipe)?.key
        val acted = proposal.copy(text = revealed ?: proposal.text)
        // A measured drag is judged on the screen that it measured, so that its result and its evidence are one screen.
        var after = outcome.measured?.after ?: run.fresh()
        var changed = Changes.outcome(before, after, key, run.settings::closed)
        // A list that ignores touches, such as a pager that turns only by its Next button, takes no fling; when it offers a scroll
        // that way, a far scroll that moved nothing turns it one page by its own scroll, as a scroll without far does (A88b).
        val paged = requested is ScreenAction.Scroll && requested.fling && outcome.done && changed == Outcome.NothingChanged &&
            key?.let(before::element)?.let { requested.direction in ScrollDirections.offered(it) } == true
        if (paged) {
            outcome = run.ports.screen.act(guarded((requested as ScreenAction.Scroll).copy(fling = false), proposal, still))
            after = run.fresh()
            changed = Changes.outcome(before, after, key, run.settings::closed)
        }
        // A step that the port stopped before anything went to the app typed nothing that the check before a send may expect.
        var safety = if (outcome.untouched) run.safety else SafetyCheck.afterAction(acted, before, after, run.safety)
        // A share target can show the chat that a press sent to only after the press has settled, such as a chat that opens
        // in a new activity on a slow phone, and the screens in between show neither (D14, D24). So a press of share flow
        // [shareFlow] is judged on the first screen that ends the flow or changes within the same screen, as a row that only
        // picks a chat does at once; after FRONT_WAIT_MILLIS, on the last screen.
        if (shareFlow != null && outcome.done) {
            var waited = 0L
            while (safety.shareFlow?.serial == shareFlow.serial && (changed == Outcome.NothingChanged || changed is Outcome.AnotherScreen) &&
                waited < FRONT_WAIT_MILLIS
            ) {
                delay(CHANGE_POLL_MILLIS)
                waited += CHANGE_POLL_MILLIS
                after = run.fresh()
                changed = Changes.outcome(before, after, key, run.settings::closed)
                safety = SafetyCheck.afterAction(acted, before, after, run.safety)
            }
        }
        run.safety = safety
        val result = when {
            !outcome.done -> Outcome.Failed(outcome.reason ?: ACTION_FAILED)
            outcome.uncertain && changed == Outcome.NothingChanged -> Outcome.Uncertain
            // A slider's result is the value that it shows now, which the completion check compares (design D19 of sub-project 6).
            call is AgentCall.SetSlider -> {
                // The value read back, which for a slider of few positions is the nearest one to the percent asked for.
                val shown = key?.let { after.element(it) }?.sliderPercent
                key?.let { run.lastSlider[it] = shown ?: call.percent }
                Outcome.SliderAt(shown, moved = key?.let { before.element(it) }?.sliderPercent != shown)
            }
            else -> changed
        }
        // A readout changes on its own screen; a tap that opened another one changed none. The observation of [after] decides it.
        val readout = if (call is AgentCall.Tap && outcome.done && result !is Outcome.AnotherScreen) DigitReadout.Tap(before, key) else null
        val extra = when {
            result == Outcome.Uncertain -> UNCERTAIN
            paged -> PAGED
            oneLine && outcome.done -> OneLineText.LEFT_OUT
            else -> null
        }?.let(Redacted::kestrel)
        val typed = (call as? AgentCall.TypeText)?.takeIf { outcome.done }
        return Done(call.tool, result, entry, detail = detail(call), after = after, extra = extra, measured = outcome.measured, readout = readout, typed = typed)
    }

    // A press carries the checks that the port runs again on the snapshot that it presses on, because the screen can change
    // between the check and the press: in test mode, test mode's check, since the element's own signs fit the Send of any chat
    // (fix-5c-selfchats-review M1); and the caller's [still], such as a loop's check that the control belongs to its row (A79).
    private fun guarded(action: ScreenAction, proposal: Proposal, still: ((ScreenSnapshot) -> Boolean)?): ScreenAction {
        val settings = run.settings.safety
        val task = run.safety
        val environment = run.settings.environment
        val testMode = { screen: ScreenSnapshot -> SafetyCheck.testModeAllows(proposal, screen, task, settings, environment) }.takeIf { settings.testMode }
        val checks = listOfNotNull(testMode, still)
        if (checks.isEmpty()) return action
        val guard = { screen: ScreenSnapshot -> checks.all { it(screen) } }
        return when (action) {
            is ScreenAction.Tap -> action.copy(guard = guard)
            is ScreenAction.LongPress -> action.copy(guard = guard)
            else -> action
        }
    }

    // Spec 8.9: said and shown only once Android took the action, so that Kestrel never says that it does what the safety check
    // or the action's own last check on the screen stopped.
    private suspend fun doing(call: AgentCall, deed: suspend () -> Deed) {
        Doing.of(call, deed())?.let { run.trace.doing(it) }
    }

    // Whether [entry] is a control. Its label can still be content, as a chip's, so [Doing] says only a known action word.
    private fun isControl(entry: TableEntry): Boolean {
        val kind = entry.className?.substringAfterLast('.').orEmpty()
        val names = kind.endsWith("Button") || kind.endsWith("Switch")
        return names && !entry.editable && !entry.password && !entry.ocr && !entry.content && !entry.redacted
    }

    // The step's own data. A text field's hint says what it is for, while its label can be the text that it holds.
    private suspend fun deed(call: AgentCall, entry: TableEntry?, before: ScreenSnapshot, category: Category): Deed = Deed(
        category = category,
        app = run.label(entry?.packageName) ?: run.observation.appLabel,
        field = entry?.key?.let(before::element)?.hint.takeIf { call is AgentCall.TypeText },
        control = entry?.takeIf(::isControl)?.label,
        payloads = run.safety.typed.map { it.text } + before.elements.filter { it.editable }.mapNotNull { it.text },
    )

    private fun detail(call: AgentCall): String? = when (call) {
        is AgentCall.Scroll -> call.direction.name.lowercase()
        is AgentCall.Swipe -> call.direction.name.lowercase()
        is AgentCall.SetSlider -> "to ${call.percent} %"
        else -> null
    }

    suspend fun openApp(call: AgentCall.OpenApp): Done {
        val app = when (val pick = AppNames.resolve(call.name, run.ports.apps.launcherApps())) {
            AppPick.None -> return Done(call.tool, Outcome.Failed(AppNames.none(call.name, ::quoted)))
            is AppPick.Several -> return Done(call.tool, Outcome.Failed(AppNames.several(pick.candidates, ::quoted)))
            is AppPick.One -> pick.app
        }
        val launch = when (val checked = run.launches.app(app.packageName)) {
            is Launches.Launch.Stop -> return Done(call.tool, checked.outcome)
            is Launches.Launch.Go -> checked.launch
        }
        return open(call, launch, app.label)
    }

    suspend fun openLink(call: AgentCall): Done {
        val link = when (call) {
            is AgentCall.OpenUrl -> call.url
            is AgentCall.OpenDeepLink -> call.uri
            else -> throw IllegalArgumentException("Not a link")
        }
        val kind = if (call is AgentCall.OpenUrl) ActionKind.OPEN_URL else ActionKind.OPEN_DEEP_LINK
        val browser = (call as? AgentCall.OpenUrl)?.browser ?: Browser.DEFAULT
        val installed = run.ports.apps.launcherApps().map { it.packageName }.toSet()
        val browserPackage = browser.packages.firstOrNull { it in installed }
        if (browser != Browser.DEFAULT && browserPackage == null) return Done(call.tool, Outcome.Failed(if (browser == Browser.FIREFOX) "Firefox is not installed" else "Chrome is not installed"))
        val packageName = when (val app = (call as? AgentCall.OpenDeepLink)?.app?.let { linkApp(it, link) }) {
            null -> browserPackage
            is LinkApp.Found -> app.packageName
            is LinkApp.Missing -> return Done(call.tool, Outcome.Failed(app.reason))
        }
        val spec = IntentSpec(IntentSpec.VIEW, link, packageName, browsable = true)
        val launch = when (val checked = run.launches.intent(spec, kind)) {
            is Launches.Launch.Stop -> return Done(call.tool, checked.outcome)
            is Launches.Launch.Go -> checked.launch
        }
        sentLink = false
        val done = open(call, launch, null)
        // The retry is Firefox's, also when Firefox is the default browser that the link resolved to (r57); only after the
        // first intent was sent, never after a pause, a refusal or a hand-over, so the link never opens unchecked (D2, D12).
        val target = launch.target
        if (!sentLink || target == null || target !in Browser.FIREFOX.packages || done.after == null) return done
        return firefox(call, done, spec, kind, target)
    }

    private sealed interface LinkApp {
        data class Found(val packageName: String) : LinkApp

        data class Missing(val reason: String) : LinkApp
    }

    // The app that `open_deep_link`'s `app` names (spec 11.4): the one rule that names an installed app ([AppNames]), among
    // the apps that open the link, which one query finds; an installed package that opens the link names that app also when
    // the launcher does not show it. The link then opens only in that app (the intent names its package); when two of its
    // activities take the link, Android asks which one, among that app's activities only. The launch check judges that app
    // as the link's target.
    private suspend fun linkApp(name: String, link: String): LinkApp {
        val wanted = name.trim()
        val handlers = run.ports.screen.handlers(IntentSpec(IntentSpec.VIEW, link, browsable = true))
        if (wanted in handlers) return LinkApp.Found(wanted)
        val apps = run.ports.apps.launcherApps()
        return when (val pick = AppNames.resolve(wanted, apps, among = handlers)) {
            is AppPick.One -> LinkApp.Found(pick.app.packageName)
            is AppPick.Several -> LinkApp.Missing(AppNames.several(pick.candidates, ::quoted))
            AppPick.None -> LinkApp.Missing(notOpening(wanted, apps))
        }
    }

    // Why [wanted] names no app that opens the link, by the same rule over all the launcher's [apps]: the app or the apps
    // that it names don't open it, also when a near name that opens it exists, or it names no installed app.
    private fun notOpening(wanted: String, apps: List<LauncherApp>): String = when (val pick = AppNames.resolve(wanted, apps)) {
        is AppPick.One -> "${quoted(pick.app.label)} doesn't open this link"
        is AppPick.Several -> "none of the apps named ${quoted(wanted)} opens this link"
        AppPick.None -> if (AppNames.isPackageName(wanted)) "no installed app ${quoted(wanted)} opens this link" else AppNames.none(wanted, ::quoted)
    }

    // Firefox's web area can stay empty (r57's bug 2023734): wait for it, send the intent once more, then say so (D11).
    private suspend fun firefox(call: AgentCall, done: Done, spec: IntentSpec, kind: ActionKind, firefox: String): Done {
        for (attempt in 0..1) {
            repeat(WAIT_POLLS) {
                val now = run.fresh()
                if (webAreaFilled(now, firefox)) return Done(call.tool, done.outcome, after = now, detail = done.detail)
                delay(POLL_MILLIS)
            }
            if (attempt == 0) {
                // The second intent is an action, so it waits at the pause gate; after a pause it is not sent, because the
                // owner may have changed the screen (D2). It is checked again as it is sent, and goes only to Firefox.
                if (run.gate()) break
                val again = when (val checked = run.launches.intent(spec, kind)) {
                    is Launches.Launch.Stop -> return Done(call.tool, checked.outcome, after = run.fresh())
                    is Launches.Launch.Go -> checked.launch
                }
                if (again.target != firefox) return Done(call.tool, Outcome.Failed(Launches.NOT_RESOLVED), after = run.fresh())
                run.launches.open(again)
            }
        }
        val now = run.fresh()
        if (webAreaFilled(now, firefox)) return Done(call.tool, done.outcome, after = now, detail = done.detail)
        return Done(call.tool, Outcome.Failed(EMPTY_PAGE), after = now)
    }

    private fun webAreaFilled(snapshot: ScreenSnapshot, browserPackage: String): Boolean {
        val areas = snapshot.elements.indices.filter {
            snapshot.elements[it].className == WEB_VIEW && snapshot.elements[it].packageName == browserPackage
        }
        return areas.any { area -> snapshot.elements.any { it.parent == area } }
    }

    suspend fun openSettings(call: AgentCall.OpenSettings): Done {
        for (action in call.page.tried) {
            // A page that no app opens is skipped for the next one of the list.
            val launch = when (val checked = run.launches.intent(IntentSpec(action))) {
                is Launches.Launch.Stop -> return Done(call.tool, checked.outcome)
                is Launches.Launch.Go -> checked.launch.takeIf { it.target != null } ?: continue
            }
            // The result names the page that opened, which can be a fallback of the page asked for (D11).
            val page = if (action in call.page.actions) call.page.wire else pageName(action)
            return open(call, launch, page)
        }
        return Done(call.tool, Outcome.Failed("this phone has no such settings page"))
    }

    // Opens what the launch check allowed, then waits up to 5 s for the screen that it opened (D11; review A M15, A2-N7).
    private suspend fun open(call: AgentCall, launch: CheckedLaunch, detail: String?): Done {
        val link = linkOf(call)
        val linkTarget = launch.target.takeIf { link != null }
        while (true) {
            if (run.gate()) return paused(call.tool, null)
            val before = run.fresh()
            // A link's question names the app that opens it by its launcher label (D32 item 12).
            val proposal = ActionMapper.proposal(
                call, run.observation.table, run.observation.appLabel,
                receivingAppLabel = linkTarget?.let { run.label(it) },
                linkTargetPackage = linkTarget,
            )
            when (val clearance = run.decide(proposal, before, call.tool, null)) {
                Clearance.Again -> continue
                is Clearance.Stop -> return clearance.done
                is Clearance.Go -> {
                    val outcome = run.acting(changes = link != null) { run.launches.open(launch) }
                    if (!outcome.done) return Done(call.tool, Outcome.Failed(outcome.reason ?: ACTION_FAILED), after = run.fresh())
                    doing(call) { Deed(clearance.category, app = if (link != null) run.label(linkTarget) else detail) }
                    if (link != null) sentLink = true
                    run.ports.screen.waitForOpened(launch.target, FRONT_WAIT_MILLIS, before)
                    val after = run.fresh()
                    run.safety = SafetyCheck.afterAction(proposal, before, after, run.safety)
                    return Done(call.tool, Changes.outcome(before, after, null, run.settings::closed), detail = detail, after = after)
                }
            }
        }
    }

    suspend fun wait(call: AgentCall.Wait): Done {
        // The app may have drawn its content while the model was choosing to wait.
        val before = run.snapshot
        var now = run.fresh()
        var outcome = Changes.outcome(before, now, null, run.settings::closed)
        var pollsLeft = call.seconds * 2
        while (outcome == Outcome.NothingChanged && pollsLeft-- > 0) {
            delay(POLL_MILLIS)
            now = run.fresh()
            outcome = Changes.outcome(before, now, null, run.settings::closed)
        }
        return Done(call.tool, outcome, after = now)
    }

    private suspend fun paused(tool: String, entry: TableEntry?): Done =
        Done(tool, result = PAUSED, summary = "Step ${run.replies}: the task was paused; nothing was done.", last = "paused; nothing was done", target = entry, after = run.fresh(), progress = false, executed = false)

    // The element still shows what the observation showed (D32 item 27).
    private fun fits(entry: TableEntry, screen: ScreenSnapshot): Boolean {
        val element = entry.key?.let(screen::element) ?: return false
        return element.label == entry.label && element.className == entry.className && element.packageName == entry.packageName &&
            element.editable == entry.editable && element.password == entry.password && element.checkable == entry.checkable
    }

    private fun linkOf(call: AgentCall): String? = when (call) {
        is AgentCall.OpenUrl -> call.url
        is AgentCall.OpenDeepLink -> call.uri
        else -> null
    }

    // "android.settings.WIRELESS_SETTINGS" is the page "wireless".
    private fun pageName(action: String): String =
        action.substringAfterLast('.').removeSuffix("_SETTINGS").lowercase().replace('_', ' ')

    private fun quoted(text: String): String = run.quoted(text)

    override fun toString(): String = "ScreenSteps"

    companion object {
        const val CHANGED_BEFORE = "the screen changed before the action; nothing was done"
        const val CHANGED_AFTER = "the screen changed after the confirmation; nothing was sent"
        const val PRESS_YOURSELF = "I can't check which row this press lands on. Please check it and press it yourself, then say 'Kestrel, continue'."
        const val UNCERTAIN = "The tap may not have worked; check the screen before trying again."
        const val PAGED = "The list did not move with the fling, so Kestrel turned it one page by its own scroll."
        const val PAUSED = "The task was paused before this action, so nothing was done."
        const val EMPTY_PAGE = "the page shows no content to Kestrel"
        const val ACTION_FAILED = "the action failed"
        const val NOTHING_TO_ACT_ON = "there is nothing to act on"
        const val FRONT_WAIT_MILLIS = 5_000L
        const val POLL_MILLIS = 500L
        private const val CHANGE_POLL_MILLIS = 100L
        private const val WAIT_POLLS = 10
        private const val WEB_VIEW = "android.webkit.WebView"
        private val WATCHED = setOf(Category.SENDING, Category.CALLS, Category.DELETING)
    }
}
