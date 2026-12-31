package dev.kestrel.agent.testing

import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.goal.HistoryPort
import dev.kestrel.agent.goal.HistoryQuery
import dev.kestrel.agent.goal.HistoryResult
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.Learning
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryEffect
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemorySpot
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.guidance.MemoryWrites
import dev.kestrel.agent.guidance.PinnedRoutine
import dev.kestrel.agent.guidance.PinnedSkill
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.guidance.RoutineWrites
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.guidance.SkillLink
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.guidance.UseRecorder
import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.agent.port.ActionGate
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.AgentClock
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.ApkLookup
import dev.kestrel.agent.port.AppsPort
import dev.kestrel.agent.port.Arrival
import dev.kestrel.agent.port.Badge
import dev.kestrel.agent.port.CalendarFilter
import dev.kestrel.agent.port.CalendarInfo
import dev.kestrel.agent.port.Capture
import dev.kestrel.agent.port.CaptureTarget
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.ClockForm
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataPort
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.EyesPort
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.FileLookup
import dev.kestrel.agent.port.FilePort
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.InstalledApp
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.LaunchShown
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.port.MediaAction
import dev.kestrel.agent.port.MediaKinds
import dev.kestrel.agent.port.NavigationApp
import dev.kestrel.agent.port.NotificationWanted
import dev.kestrel.agent.port.NotificationWatch
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.agent.port.RecentContacts
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.ScreenPort
import dev.kestrel.agent.port.ScreenshotConsent
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.port.TimedWait
import dev.kestrel.agent.port.TimerNotice
import dev.kestrel.agent.port.TravelMode
import dev.kestrel.agent.port.WaitEnd
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.providers.chat.ImageType
import dev.kestrel.providers.chat.Part
import dev.kestrel.safety.Confirmation
import dev.kestrel.safety.HandOver
import dev.kestrel.safety.TextPlace
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.yield
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A screen that the tests script (design D27): it starts at one snapshot and moves to another when an action matches one
 * of its rules; a `SetText` without a rule writes the text into its field. It records every action. A null snapshot is a
 * service that is not connected.
 */
class FakeScreen(first: ScreenSnapshot?) : ScreenPort {
    private class Rule(val matches: (ScreenAction, ScreenSnapshot) -> Boolean, val next: (ScreenSnapshot) -> ScreenSnapshot?)

    private val rules = mutableListOf<Rule>()
    var current: ScreenSnapshot? = first
    val actions = mutableListOf<ScreenAction>()
    val badges = mutableListOf<List<Badge>>()
    var resolver: (IntentSpec) -> String? = { it.packageName }

    /** The installed packages: [handlers] names those of them that [resolver] resolves as their own, as Android's query does. */
    var installed: Set<String> = emptySet()

    /** How often [resolve] and [handlers] asked the package manager. */
    var resolves = 0
    var handlerQueries = 0
    var outcome: (ScreenAction) -> ActionOutcome = { ActionOutcome(done = true, method = "fake") }

    /** Runs before each snapshot is read: a test may change the screen here, as an app that draws its next window late. */
    var onSnapshot: () -> Unit = {}

    /**
     * Runs at the start of each action, as the app's screen first waits for the confirmation card to close: a test may
     * change the world here, while the action waits.
     */
    var beforeAct: suspend (ScreenAction) -> Unit = {}

    /** After an action that [matches] on the current screen, the screen becomes what [next] makes of it. */
    fun on(matches: (ScreenAction, ScreenSnapshot) -> Boolean, next: (ScreenSnapshot) -> ScreenSnapshot?) {
        rules += Rule(matches, next)
    }

    /** A tap or long press on the element labelled [label] shows [next]. */
    fun onTap(label: String, next: ScreenSnapshot) = on({ action, screen ->
        val key = (action as? ScreenAction.Tap)?.key ?: (action as? ScreenAction.LongPress)?.key
        key != null && screen.element(key)?.label == label
    }) { next }

    /** Opening anything (an app, a link, a page or an app's screen) shows [next]. */
    fun onOpen(next: ScreenSnapshot) = on({ action, _ -> action is ScreenAction.Launch }) { next }

    override suspend fun snapshot(): ScreenSnapshot? {
        onSnapshot()
        return current
    }

    /**
     * What a read past every cache shows when the screen changed without an event that Kestrel has handled yet: [snapshot]
     * still gives [current], and [reread] gives this. Null: the screen is [current].
     */
    var unreported: ScreenSnapshot? = null

    val changes = MutableStateFlow(0L)
    var watching = false
        private set

    override suspend fun watchScreen(block: suspend (StateFlow<Long>) -> Unit): Boolean {
        check(!watching)
        watching = true
        try {
            block(changes)
            return true
        } finally {
            watching = false
        }
    }

    override suspend fun reread(): ScreenSnapshot? {
        onSnapshot()
        return unreported ?: current
    }

    override suspend fun act(action: ScreenAction): ActionOutcome {
        beforeAct(action)
        return perform(action)
    }

    override suspend fun act(action: ScreenAction, gate: ActionGate): ActionOutcome {
        beforeAct(action)
        return gate.run { perform(action) }
    }

    /** The keys of the fields that have one line, which keep a line break that is set into them, as Android's do. */
    val oneLineFields = mutableSetOf<String>()

    override suspend fun takesLineBreaks(key: String, expect: Expect): Boolean = key !in oneLineFields

    private fun perform(action: ScreenAction): ActionOutcome {
        actions += action
        val result = outcome(action)
        if (!result.done) return result
        val screen = current ?: return result
        if (action is ScreenAction.SetText && screen.element(action.key)?.text.orEmpty() != action.held) {
            return ActionOutcome(done = false, reason = HELD_CHANGED, untouched = true)
        }
        val rule = rules.firstOrNull { it.matches(action, screen) }
        current = when {
            rule != null -> rule.next(screen)
            action is ScreenAction.SetText -> typed(screen, action.key, action.text, action.place)
            action is ScreenAction.SetSlider -> screen.copy(elements = screen.elements.map { if (it.key == action.key) it.copy(sliderPercent = action.percent) else it })
            else -> screen
        }
        return result
    }

    override suspend fun resolve(intent: IntentSpec): String? {
        resolves++
        return resolver(intent)
    }

    override suspend fun handlers(intent: IntentSpec): Set<String> {
        handlerQueries++
        val candidates = intent.packageName?.let(::setOf) ?: installed
        return candidates.filterTo(mutableSetOf()) { resolver(intent.copy(packageName = it)) == it }
    }

    /** What each launch opened, in order. */
    val launched: List<CheckedLaunch.Opens> get() = actions.mapNotNull { (it as? ScreenAction.Launch)?.launch?.opens }

    /** The intents that the launches sent, in order. */
    val sent: List<IntentSpec> get() = launched.mapNotNull { (it as? CheckedLaunch.Opens.Activity)?.intent }

    override suspend fun showBadges(badges: List<Badge>) {
        this.badges += badges
    }

    override suspend fun hideBadges() = Unit

    /** Whether the app that [waitForFront] waits for comes to the front in time. */
    var inFront: (String?) -> Boolean = { true }

    override suspend fun waitForFront(packageName: String?, millis: Long, before: String?): Boolean = inFront(packageName)

    /**
     * How long the waits for a launch's screen took, as the app's wait takes them: no time for a new window, or for the
     * window in front with other elements; [LaunchShown.ALREADY_SHOWN_MILLIS] for the window in front unchanged; the whole
     * wait when [inFront] says that the app did not come.
     */
    var launchWaitMillis = 0L

    override suspend fun waitForOpened(packageName: String?, millis: Long, before: ScreenSnapshot): LaunchShown {
        if (!inFront(packageName)) return LaunchShown.NOT_SHOWN.also { launchWaitMillis += millis }
        val window = current?.let(ScreenTree::frontWindow)?.id
        val shown = { screen: ScreenSnapshot? -> screen?.elements?.filter { it.windowId == window } }
        if (window == null || window != ScreenTree.frontWindow(before)?.id || shown(current) != shown(before)) return LaunchShown.OPENED
        launchWaitMillis += LaunchShown.ALREADY_SHOWN_MILLIS
        return LaunchShown.ALREADY_SHOWN
    }

    override fun toString(): String = "FakeScreen(actions=${actions.size})"

    companion object {
        /** Why nothing was typed into a field whose text changed after Kestrel read it. */
        const val HELD_CHANGED = "The field's text changed."

        /** [screen] with [text] in the field with [key], as Android shows a typed field. */
        fun typed(screen: ScreenSnapshot, key: String, text: String, place: TextPlace = TextPlace.WHOLE): ScreenSnapshot = screen.copy(
            elements = screen.elements.map { field ->
                if (field.key != key) return@map field
                val whole = place.result(field.text.orEmpty(), text)
                field.copy(text = whole, label = whole.ifEmpty { field.hint })
            },
        )
    }
}

/** The owner as the tests script him (design D27): queues of answers, and records of what Kestrel said and asked. */
class FakeOwner : OwnerPort {
    val answers = ArrayDeque<Answer>()
    val confirms = ArrayDeque<ConfirmEnd>()
    val handOverEnds = ArrayDeque<HandOverEnd>()
    val permissionEnds = ArrayDeque<PermissionEnd>()
    val gates = ArrayDeque<Gate>()
    val said = mutableListOf<String>()
    val asked = mutableListOf<Pair<String, AnswerKind>>()

    /** Each question's choices, in the order of [asked]. */
    val choices = mutableListOf<List<String>>()

    /** Each question's highest number, in the order of [asked]. */
    val highest = mutableListOf<Int>()
    val confirmations = mutableListOf<Confirmation>()
    val handOvers = mutableListOf<HandOver>()
    val permissions = mutableListOf<List<String>>()

    /** The answers of [leaveKestrel], whether Kestrel's own screen left within the wait; none left means that it stayed. */
    val leaves = ArrayDeque<Boolean>()

    /** Runs when the task waits for Kestrel's own screen to leave: a test may change the screen here. */
    var onLeave: suspend () -> Unit = {}

    /** Runs when a confirmation is asked, before its answer: a test may cancel the task's job here (a touch). */
    var onConfirm: suspend (Confirmation) -> Unit = {}

    /** Runs after Kestrel spoke: a test may change the screen here. */
    var onSay: suspend (String) -> Unit = {}

    /** Runs when a question is asked, before its answer: a test may change the screen here. */
    var onAsk: suspend (String) -> Unit = {}

    override suspend fun say(text: String) {
        said += text
        onSay(text)
    }

    override suspend fun ask(question: String, kind: AnswerKind, choices: List<String>, highest: Int): Answer {
        asked += question to kind
        this.choices += choices
        this.highest += highest
        onAsk(question)
        return answers.removeFirstOrNull() ?: Answer.Silence
    }

    override suspend fun confirm(confirmation: Confirmation): ConfirmEnd {
        confirmations += confirmation
        onConfirm(confirmation)
        return confirms.removeFirstOrNull() ?: ConfirmEnd.NO
    }

    override suspend fun handOver(handOver: HandOver): HandOverEnd {
        handOvers += handOver
        return handOverEnds.removeFirstOrNull() ?: HandOverEnd.CANCELLED
    }

    /** The waits for a time, by their words, in order. */
    val waits = mutableListOf<String>()

    /** What happens during each wait and how it ends: a test moves its clock, or changes the screen, here. */
    var onWait: suspend (TimedWait) -> WaitEnd = { WaitEnd.TIME }

    override suspend fun <T> whileWaiting(wait: TimedWait, block: suspend (Deferred<WaitEnd>) -> T): T {
        waits += wait.words
        return coroutineScope {
            block(
                async {
                    // What Kestrel says as the wait begins comes first, as in any real wait.
                    yield()
                    onWait(wait)
                },
            )
        }
    }

    /** How often the task took the phone back that the owner had since a wait. */
    var taken = 0
        private set

    override suspend fun takePhone() {
        taken++
    }

    override suspend fun askPermission(permissions: List<String>, why: String): PermissionEnd {
        this.permissions += permissions
        return permissionEnds.removeFirstOrNull() ?: PermissionEnd.REFUSED
    }

    override suspend fun gate(): Gate = gates.removeFirstOrNull() ?: Gate.GO

    override suspend fun leaveKestrel(): Boolean {
        onLeave()
        return leaves.removeFirstOrNull() ?: false
    }

    override fun toString(): String = "FakeOwner(asked=${asked.size}, confirmations=${confirmations.size})"
}

/** The data tools as the tests script them: one answer per tool, the next answer first when a queue holds one. */
class FakeData : DataPort {
    var timerNotices: (String) -> List<TimerNotice>? = { null }
    val results = mutableMapOf<String, ArrayDeque<DataResult>>()
    val calls = mutableListOf<String>()

    /** The name that `find_contact` and `add_contact` and the place that `navigate` got, in order. */
    val names = mutableListOf<String>()

    /** The handles that `delete_contact` got, in order. */
    val refs = mutableListOf<String>()

    /** The package that each `share_media` got, in order. */
    val shares = mutableListOf<String>()

    /** The calendar ids and the page that each `list_events` got, in order. */
    val eventReads = mutableListOf<Pair<Set<Long>?, Int>>()

    /** Whether each `set_alarm` asked the clock app to show its alarms, in order (plan 9A). */
    val alarmShowsClock = mutableListOf<Boolean>()

    /** The calendars with events in the days, which a `list_events` with a calendar picks from. */
    var calendarsFound: List<CalendarInfo> = emptyList()
    var forgotten = false

    /** The words that each `web_search` and the address that each `web_fetch` got, in order. */
    val webRequests = mutableListOf<String>()

    /** What each `web_search` costs. */
    var searchCost: ModelUsage? = null

    /** The addresses behind the numbers of the task's web results. */
    override val webAddresses = mutableMapOf<String, String>()

    /** Runs on every call, before its answer: a test may change the screen here, as an intent would. */
    var onCall: (String) -> Unit = {}

    /** Runs before each answer that a tool waits for: a test may hold the phone here. */
    var onAnswer: suspend (String) -> Unit = {}

    fun answer(tool: String, vararg results: DataResult) {
        this.results.getOrPut(tool) { ArrayDeque() } += results
    }

    private suspend fun next(tool: String): DataResult {
        calls += tool
        onCall(tool)
        onAnswer(tool)
        val queue = results[tool] ?: return DataResult.Failed("the test gave no answer")
        return if (queue.size > 1) queue.removeFirst() else queue.firstOrNull() ?: DataResult.Failed("the test gave no answer")
    }

    override suspend fun findContact(name: String) = next("find_contact").also { names += name }
    override suspend fun findMedia(from: LocalDate, until: LocalDate, kinds: MediaKinds) = next("find_media")
    override suspend fun shareMedia(packageName: String, items: List<String>) = next("share_media").also { shares += packageName }
    override suspend fun listEvents(from: LocalDate, to: LocalDate, calendars: CalendarFilter?, page: Int): DataResult {
        val ids = calendars?.let { filter -> filter.ids(calendarsFound) ?: return CalendarFilter.failed(calendarsFound).also { calls += "list_events" } }
        return next("list_events").also { eventReads += ids to page }
    }
    override suspend fun createEvent(title: String, start: LocalDateTime, end: LocalDateTime?, location: String?) = next("create_event")
    override suspend fun setAlarm(hour: Int, minute: Int, label: String?, days: List<DayOfWeek>, showClock: Boolean) = next("set_alarm").also { alarmShowsClock += showClock }
    override fun showAlarms() = IntentSpec("android.intent.action.SHOW_ALARMS")
    override suspend fun setTimer(seconds: Int, label: String?) = next("set_timer")
    override suspend fun timerNotices(packageName: String): List<TimerNotice>? = timerNotices.invoke(packageName)
    override suspend fun listNotifications() = next("list_notifications")

    /** What each `wait_for_notification` watched for, in order. */
    val wanted = mutableListOf<NotificationWanted>()
    override suspend fun watchNotifications(wanted: NotificationWanted) = next("wait_for_notification").also { this.wanted += wanted }
    override suspend fun listSms(from: String?, limit: Int) = next("list_sms")
    override suspend fun composeSms(number: String, text: String) = next("compose_sms")
    override suspend fun listCalls(limit: Int) = next("list_calls")
    override suspend fun getLocation() = next("get_location")
    override suspend fun mediaControl(action: MediaAction) = next("media_control")
    override suspend fun navigate(app: NavigationApp, to: String, mode: TravelMode?) = next("navigate").also { names += to }
    override suspend fun addContact(name: String, number: String) = next("add_contact").also { names += name }
    override suspend fun deleteContact(ref: String) = next("delete_contact").also { refs += ref }
    override suspend fun webSearch(query: String, spent: (ModelUsage) -> Unit): DataResult {
        searchCost?.let(spent)
        return next("web_search").also { webRequests += query }
    }
    override suspend fun webFetch(address: String) = next("web_fetch").also { webRequests += address }

    override val files = FakeFiles()

    override fun forgetTask() {
        forgotten = true
    }

    override fun toString(): String = "FakeData(calls=${calls.size})"
}

/** A watch for a notification as a test scripts it: [come] is what arrives, and null what a lost access gives; [lostAt] and [unsureAt] say since when. */
class FakeWatch(override val there: Boolean = false) : NotificationWatch {
    val come = CompletableDeferred<Arrival?>()
    var lostAt: Long? = null
    var unsureAt: Pair<String, Long>? = null
    var closed = false
        private set

    override fun lost(until: Long): Boolean = lostAt?.let { it <= until } == true

    override fun unsure(until: Long): String? = unsureAt?.takeIf { it.second <= until }?.first

    override val first get() = come

    override fun close() {
        closed = true
    }

    override fun toString(): String = "FakeWatch(there=$there, closed=$closed)"
}

/** The file tools as the tests script them. */
class FakeFiles : FilePort {
    /** Whether Android gives All-files access now, which a test may take back during a run. */
    var access = true

    /** What `list_files` answers, in order; the last answer stays. */
    val lists = ArrayDeque<DataResult>()

    /** The calls that reached the port, in order. */
    val calls = mutableListOf<String>()

    override fun allowed(): Boolean = access

    override suspend fun list(folder: String?, name: String?, type: FileType?, sort: FileSort, page: Int): DataResult {
        calls += "list $folder $name $type $sort $page"
        return if (lists.size > 1) lists.removeFirst() else lists.firstOrNull() ?: DataResult.Ok(emptyList())
    }

    /** The files as they are now, by their numbers. */
    val items = mutableMapOf<String, FileItem>()

    /** What `read_file` answers, in order; the last answer stays. */
    val texts = ArrayDeque<DataResult>()

    /** Runs at each reading: a test may change the file here. */
    var onRead: () -> Unit = {}

    override suspend fun find(number: String): FileLookup = items[number]?.let { FileLookup.Found(it) } ?: FileLookup.Failed("list_files gave no $number in this task")

    override suspend fun read(item: FileItem): DataResult {
        calls += "read ${item.path}"
        onRead()
        return if (texts.size > 1) texts.removeFirst() else texts.first()
    }

    /** Why `move_file` or `delete_file` cannot run, which a test sets. */
    var refusal: String? = null

    /** What `move_file` and `delete_file` answer. */
    var changed: DataResult = DataResult.Ok(listOf(DataLine("done", emptyList())))

    /** Runs before each move and delete: a test may hold the store of files here. */
    var onChange: suspend () -> Unit = {}

    override suspend fun target(item: FileItem, folder: String?, name: String?): FileLookup =
        refusal?.let { FileLookup.Failed(it) } ?: FileLookup.Found(item.copy(path = "${folder ?: item.folder}/${name ?: item.name}"))

    override suspend fun move(item: FileItem, target: FileItem): DataResult {
        onChange()
        return changed.also { calls += "move ${item.path} ${target.path}" }
    }

    override suspend fun undeletable(item: FileItem): String? = refusal

    override suspend fun delete(item: FileItem): DataResult {
        onChange()
        return changed.also { calls += "delete ${item.path}" }
    }

    /** What `open_file` answers: a PDF's intent unless a test sets another answer. */
    var opens: DataResult = DataResult.Opens(
        IntentSpec(IntentSpec.VIEW, "content://dev.kestrel.files/storage/a.pdf", type = "application/pdf", readable = listOf("content://dev.kestrel.files/storage/a.pdf"), ownFile = true),
        "Kestrel opened the file.",
    )

    override suspend fun open(item: FileItem): DataResult = opens

    /** What `install_apk` reads of the file, and the app that is installed when it looks again. */
    var apk: ApkLookup = ApkLookup.Failed("the test gave no APK")
    var installedLater: InstalledApp? = null

    override suspend fun apk(item: FileItem): ApkLookup = apk

    override suspend fun installed(packageName: String): InstalledApp? = installedLater

    override fun forget() = Unit

    override fun toString(): String = "FakeFiles(access=$access)"
}

class FakeApps(val apps: List<LauncherApp> = DEFAULT) : AppsPort {
    /** Makes the launcher's read fail, as a package manager that cannot be read does. */
    var fails = false

    override suspend fun launcherApps(): List<LauncherApp> {
        check(!fails) { "The test's launcher failed" }
        return apps
    }

    override suspend fun label(packageName: String): String? = apps.firstOrNull { it.packageName == packageName }?.label

    override fun toString(): String = "FakeApps(${apps.size})"

    companion object {
        val DEFAULT = listOf(
            LauncherApp("Viber", "com.viber.voip", "26.1"),
            LauncherApp("Telegram", "org.telegram.messenger", "12.2"),
            LauncherApp("Gmail", "com.google.android.gm", "2026.11"),
            LauncherApp("Settings", "com.android.settings", "17"),
            LauncherApp("Waze", "com.waze", "5.12"),
            LauncherApp("Firefox", "org.mozilla.firefox", "160.0"),
            LauncherApp("Kestrel fixtures", "dev.kestrel.testapp", "1.0"),
            LauncherApp("Kestrel", "dev.kestrel", "0.5"),
        )
    }
}

/** The found contacts as a test keeps them (plan 8F): [found] in the order of their adds. */
class FakeRecentContacts : RecentContacts {
    val found = mutableListOf<String>()

    override suspend fun add(names: List<String>) {
        found += names
    }

    override fun toString(): String = "FakeRecentContacts(found=${found.size})"
}

/** The screenshot approvals as a test keeps them (plan 8F): [approvals] by app and provider. */
class FakeScreenshotConsent : ScreenshotConsent {
    val approvals = mutableSetOf<Pair<String, String>>()

    override suspend fun approved(packageName: String, providerId: String): Boolean = (packageName to providerId) in approvals

    override suspend fun approve(packageName: String, providerId: String) {
        approvals += packageName to providerId
    }

    override fun toString(): String = "FakeScreenshotConsent(approvals=${approvals.size})"
}

class FakeLog : TaskLog {
    val entries = mutableListOf<Pair<TaskLog.Kind, String>>()

    override suspend fun write(kind: TaskLog.Kind, text: String) {
        entries += kind to text
    }

    fun texts(kind: TaskLog.Kind): List<String> = entries.filter { it.first == kind }.map { it.second }

    override fun toString(): String = "FakeLog(${entries.size})"
}

/** Kestrel's clock in the tests: the time moves only when a test moves it, or by [step] on every reading. */
class FakeClock(var step: Long = 0) : AgentClock {
    var elapsed = 0L
    var time: ZonedDateTime = ZonedDateTime.of(2026, 11, 20, 10, 20, 0, 0, ZoneId.of("Europe/Belgrade"))

    override fun elapsedMillis(): Long = elapsed.also { elapsed += step }

    override fun now(): ZonedDateTime = time

    override var form = ClockForm.TWENTY_FOUR

    override fun toString(): String = "FakeClock(elapsed=$elapsed)"
}

/**
 * Kestrel's eyes in the tests: a capture of [width] × [height], the given OCR lines, and a fixed JPEG. [captures] counts
 * the captures and [targets] holds the window that each one asked for; [front], when a test sets it, gives the screen at
 * the moment of a capture, which then refuses a target that is no longer in front, as the app's eyes do. Each box that
 * the default image's `pixels` was asked for is in [pixelBoxes], in screen coordinates. [onRead] runs on every OCR pass,
 * before its lines: a test may change the screen here.
 */
class FakeEyes(var lines: List<OcrLine>? = emptyList(), var capture: Capture? = null) : EyesPort {
    var closed = 0
    var captures = 0
    var onRead: suspend () -> Unit = {}
    var front: (suspend () -> ScreenSnapshot?)? = null
    val targets = mutableListOf<CaptureTarget>()
    val pixelBoxes = mutableListOf<IntRect>()

    /** The areas that the default capture blacked out, as parts that other windows cover. */
    var blocked: List<IntRect> = emptyList()
    val encoded = mutableListOf<Pair<List<IntRect>, List<Badge>>>()

    /** The pixels of a box of the default image, in its coordinates; plain white unless a test draws on them. */
    var draw: (IntRect) -> IntArray = { box -> IntArray(box.width * box.height) { WHITE } }

    /** The area of each call of [encode], null for the whole capture. */
    val areas = mutableListOf<IntRect?>()

    override suspend fun capture(target: CaptureTarget, eligible: (ScreenSnapshot) -> Boolean): Capture {
        targets += target
        front?.invoke()?.let { if (!target.inFront(it) || !eligible(it)) return Capture.NotNow("moved on") }
        return (
            capture ?: Capture.Captured(
                image = object : Capture.Image {
                    override val width = 1080
                    override val height = 2400

                    override fun pixels(box: IntRect): IntArray {
                        pixelBoxes += box
                        return draw(box)
                    }

                    override fun close() {
                        closed++
                    }
                },
                originX = 0,
                originY = 0,
                appPixels = listOf(IntRect(0, 0, 1080, 2400)),
                blocked = blocked,
            )
            ).also { captures++ }
    }

    /** The regions of each call of [read], in order. */
    val regions = mutableListOf<List<IntRect>>()

    override suspend fun read(capture: Capture.Captured, regions: List<IntRect>, exclude: List<IntRect>): List<OcrLine>? {
        this.regions += regions
        onRead()
        return lines
    }

    override suspend fun encode(capture: Capture.Captured, masks: List<IntRect>, marks: List<Badge>, area: IntRect?): Part.Image {
        encoded += masks to marks
        areas += area
        return Part.Image(ImageType.JPEG, byteArrayOf(1, 2, 3))
    }

    /** The lines that each call of [once] got; [merge] gives its result. */
    val merged = mutableListOf<List<OcrLine>>()
    var merge: (List<OcrLine>) -> List<OcrLine> = { it }

    override fun once(lines: List<OcrLine>): List<OcrLine> {
        merged += lines
        return merge(lines)
    }

    override fun toString(): String = "FakeEyes"

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}

/**
 * The goal around a run as the tests script it (design 5.4 of sub-project 7): [steering] waits until the loop drains it,
 * and the steps that started and the checklists and traces that the run reported are kept in order. [onTake] runs each
 * time the loop drains.
 */
class FakeGoal : GoalPort {
    override val pendingInputs = kotlinx.coroutines.flow.MutableStateFlow(0)
    override val steeringWaiting: Boolean get() = steering.isNotEmpty()
    val steering = ArrayDeque<Steer>()
    val steps = mutableListOf<Int>()

    /** What the run said that it was doing, in order. */
    val doings = mutableListOf<String>()
    val checklists = mutableListOf<Checklist>()
    val traces = mutableListOf<TraceEntry>()

    /** The run's events for the transcript, in their order (plan 8A); [eventFailure], when set, fails each one instead. */
    val events = mutableListOf<TurnEvent>()
    var eventFailure: Exception? = null
    var onTake: () -> Unit = {}

    /** An earlier round of the goal, or the record that a restore read, typed a vault value (plan 8E). */
    var earlierSecret = false

    /** Runs first on every trace, before the goal keeps it. */
    var onTraced: (TraceEntry) -> Unit = {}

    override val secretTyped: Boolean get() = earlierSecret || TraceEntry.SecretTyped in traces

    /** An earlier round of the goal, or the record that a restore read, used a web tool (D55). */
    var earlierWeb = false

    override val webUsed: Boolean get() = earlierWeb || TraceEntry.WebUsed in traces

    override val screenWaitUsed: Boolean get() = TraceEntry.ScreenWaitUsed in traces

    /** The id of the goal's conversation (plan 8H), none by default. */
    var conversationId: String? = null

    override val conversation: String? get() = conversationId

    /** Answers each of the goal's screen turns: true when it waited for an instant command (design 6.5 of sub-project 7). */
    var screenTurn: suspend () -> Boolean = { false }
    var screenTurns = 0
    var holdsScreen = true
        private set

    override fun releaseScreen() {
        holdsScreen = false
    }

    override suspend fun takeScreen(): Boolean {
        screenTurns++
        return screenTurn().also { holdsScreen = true }
    }

    override fun takeSteering(): List<Steer> {
        onTake()
        return steering.toList().also { steering.clear() }
    }

    override fun stepStarted(step: Int) {
        steps += step
    }

    override fun doing(text: String) {
        doings += text
    }

    override suspend fun checklistChanged(checklist: Checklist) {
        checklists += checklist
    }

    override suspend fun traced(entry: TraceEntry) {
        onTraced(entry)
        traces += entry
    }

    override suspend fun event(event: TurnEvent) {
        eventFailure?.let { throw it }
        events += event
    }

    override fun lastEvents(events: List<TurnEvent>) {
        eventFailure?.let { throw it }
        this.events += events
    }

    override fun toString(): String =
        "FakeGoal(steering=${steering.size}, steps=${steps.size}, checklists=${checklists.size}, traces=${traces.size}, events=${events.size})"
}

/** The search over past conversations as the tests script it: [result] for every query, or a failure with [fails]. */
class FakeHistory(var result: HistoryResult = HistoryResult(emptyList())) : HistoryPort {
    val queries = mutableListOf<HistoryQuery>()
    var fails = false

    override suspend fun search(query: HistoryQuery): HistoryResult {
        queries += query
        if (fails) throw IllegalStateException("The test's archive failed")
        return result
    }

    override fun toString(): String = "FakeHistory(queries=${queries.size})"
}

/**
 * The owner's instructions as a test pins them (plan 8C): [files] in the store's order; [reads] counts the run's reads,
 * and while [fails] is true, each read fails, as a store that cannot be read does. [learning] may be shared by the runs
 * of several harnesses, as the store's is (plan 8E). [skills], [routines] and the texts of the skills' files by their
 * revisions ([skillTexts]) are the pin's of plan 8F, and [routineWrites] its context's routines; [uses] records the runs'
 * uses (plan 8H).
 */
class FakeGuidance(
    var files: List<InstructionFile> = emptyList(),
    var memory: List<MemoryFile> = emptyList(),
    override val learning: FakeLearning = FakeLearning(),
    var skills: List<PinnedSkill> = emptyList(),
    var routines: List<PinnedRoutine> = emptyList(),
    var skillTexts: Map<String, String> = emptyMap(),
    override val routineWrites: FakeRoutineWrites = FakeRoutineWrites(),
    override val uses: FakeUses = FakeUses(),
    override var routes: dev.kestrel.agent.guidance.RouteMemory? = null,
) : GuidancePort {
    var reads = 0
        private set
    var fails = false

    override val writes = FakeMemoryWrites()

    override suspend fun instructions(): List<InstructionFile> {
        reads++
        check(!fails) { "The test's store of customizations failed" }
        return files
    }

    override suspend fun memory(): List<MemoryFile> {
        reads++
        check(!fails) { "The test's store of customizations failed" }
        return memory
    }

    override suspend fun skills(): List<PinnedSkill> {
        reads++
        check(!fails) { "The test's store of customizations failed" }
        return skills
    }

    override suspend fun skillFile(link: SkillLink): String? {
        reads++
        check(!fails) { "The test's store of customizations failed" }
        return skillTexts[link.revision]
    }

    override suspend fun routines(): List<PinnedRoutine> {
        reads++
        check(!fails) { "The test's store of customizations failed" }
        return routines
    }

    override fun toString(): String = "FakeGuidance(files=${files.size}, memory=${memory.size}, skills=${skills.size}, routines=${routines.size}, reads=$reads)"

    companion object {
        /**
         * A file at `instructions/<name>.instructions.md` (or [path]) of revision `r-<name>` with [text], last used
         * successfully at [lastUse] (plan 8H).
         */
        fun file(name: String, applies: Applies, text: String, description: String? = null, path: String? = null, lastUse: Long? = null) =
            InstructionFile(path ?: "instructions/$name.instructions.md", "r-$name", name, description, applies, text, lastUse = lastUse)

        /**
         * A usable skill at `skills/<name>/SKILL.md` of revision `r-<name>` with [body] (plan 8F), linking to [links], each a
         * file of the folder of revision `r-<name>/<file>`, whose texts a test puts into [skillTexts] by [linkRevision], and
         * last used successfully at [lastUse] (plan 8H).
         */
        fun skill(
            name: String,
            description: String,
            body: String,
            version: String? = null,
            modelInvocable: Boolean = true,
            userInvocable: Boolean = true,
            links: List<String> = emptyList(),
            lastUse: Long? = null,
        ) = PinnedSkill(
            name, "skills/$name/SKILL.md", "r-$name", description, version, modelInvocable, userInvocable, body,
            links.map { SkillLink(it, "skills/$name/$it", linkRevision(name, it)) }, lastUse,
        )

        /** The revision of [skill]'s linked [file] as [skill] makes it. */
        fun linkRevision(skill: String, file: String) = "r-$skill/$file"

        /** [routine] as a command pinned it (plan 8F): at `skills/<its name>/routine.json` of revision `r-<its name>`. */
        fun pinned(routine: Routine): PinnedRoutine {
            val slug = routine.name.lowercase().replace(' ', '-')
            return PinnedRoutine("skills/$slug/routine.json", "r-$slug", routine)
        }
    }
}

/**
 * The memory's writes as a test checks them (plan 8E): [checks] and [applied] record what the run asked; [decide] makes
 * a check's answer, by default ready with the change's entry as [MemoryCheck.Ready.shown]; [write] makes an apply's.
 */
class FakeMemoryWrites : MemoryWrites {
    val checks = mutableListOf<MemoryChange>()
    val applied = mutableListOf<Pair<MemoryCheck.Ready, MemoryAuthor>>()
    var decide: (MemoryChange) -> MemoryCheck = { change ->
        val spot = MemorySpot("memory/owner.md", 0, "r-owner")
        // The entry that a replacement replaces: a change's own words, or for an edit the entry at its spot, by its index.
        val (effect, shown) = when (change) {
            is MemoryChange.Add -> MemoryEffect.Add to change.entry
            is MemoryChange.Remember -> MemoryEffect.Add to "${change.key} = ${change.value}"
            is MemoryChange.Change -> MemoryEffect.Replace(change.entry, spot) to change.replacement
            is MemoryChange.Remove -> MemoryEffect.Remove(spot) to change.entry
            is MemoryChange.Edited -> (change.spot?.let { MemoryEffect.Replace("entry ${it.index}", spot) } ?: MemoryEffect.Add) to change.entry
            is MemoryChange.Deleted -> MemoryEffect.Remove(spot) to "entry ${change.spot.index}"
        }
        MemoryCheck.Ready(change, effect, "memory/owner.md", shown, "i-owner", "r-owner", shown.encodeToByteArray())
    }
    var write: (MemoryCheck.Ready) -> MemoryWrite = { MemoryWrite.Done(it.path) }

    /** Runs before each write: a test may hold the store here. */
    var onApply: suspend () -> Unit = {}

    override suspend fun check(change: MemoryChange): MemoryCheck = decide(change).also { checks += change }

    override suspend fun apply(ready: MemoryCheck.Ready, author: MemoryAuthor): MemoryWrite {
        onApply()
        return write(ready).also { applied += ready to author }
    }

    override fun toString(): String = "FakeMemoryWrites(checks=${checks.size}, applied=${applied.size})"
}

/**
 * The learning loop as a test sees it (plan 8E): [calls] counts the proposals' calls of both kinds, [proposed] records the
 * routes' drafts and [proposedMemory] the memory entries' (plan 8H), and [suggestions] and [memories] are what a route's and
 * a memory entry's proposal return. [offered] records the skill offers' signatures, recordings and conversations, which
 * [offer] answers (none by default), and [staged] the drafts that the owner's yes brought, which [staging] answers; Accept
 * of [offer]'s id wants its draft with the offered recording (plan 8H).
 */
class FakeLearning : Learning {
    var calls = 0
        private set
    val proposed = mutableListOf<RouteDraft>()
    val proposedMemory = mutableListOf<MemoryDraft>()
    var suggestions: List<SuggestionRef> = emptyList()
    var memories: List<SuggestionRef> = emptyList()
    val answers = mutableListOf<Pair<String, SuggestionAnswer>>()
    val offered = mutableListOf<Triple<String, Recording, String?>>()
    var offer: SuggestionRef.SkillOffer? = null
    val staged = mutableListOf<Pair<String, SkillDraft>>()
    var staging: (SkillDraft) -> DraftStaging = { DraftStaging.Staged("group-1", 2, it.name) }

    override suspend fun proposeRoutes(drafts: List<RouteDraft>): List<SuggestionRef> {
        calls++
        proposed += drafts
        return suggestions
    }

    override suspend fun proposeMemory(drafts: List<MemoryDraft>): List<SuggestionRef> {
        calls++
        proposedMemory += drafts
        return memories
    }

    override suspend fun offerSkill(signature: String, recording: Recording, conversation: String?): SuggestionRef? {
        offered += Triple(signature, recording, conversation)
        return offer
    }

    override suspend fun stageDraft(offer: String, draft: SkillDraft): DraftStaging {
        staged += offer to draft
        return staging(draft)
    }

    override suspend fun answer(id: String, answer: SuggestionAnswer): SuggestionOutcome {
        answers += id to answer
        val offered = offered.lastOrNull()
        return when {
            answer == SuggestionAnswer.REJECT -> SuggestionOutcome.Rejected
            id == offer?.id && offered != null -> SuggestionOutcome.DraftWanted(id, offered.second, offered.third)
            else -> SuggestionOutcome.Accepted("instructions/apps/x.instructions.md")
        }
    }

    override fun toString(): String = "FakeLearning(proposed=${proposed.size}, proposedMemory=${proposedMemory.size}, offered=${offered.size})"
}

/**
 * The store's recorder of a run's use as a test sees it (plan 8H): [recorded] holds each use that it got, in order;
 * [onRecord] runs first on each, where a test may make the recording fail or block its thread.
 */
class FakeUses : UseRecorder {
    val recorded = mutableListOf<RunUse>()
    var onRecord: suspend (RunUse) -> Unit = {}

    override suspend fun record(use: RunUse) {
        onRecord(use)
        recorded += use
    }

    override fun toString(): String = "FakeUses(recorded=${recorded.size})"
}

/**
 * A context's routines as a test keeps them (plan 8F): [routines] are the approved ones, [save] replaces a routine with
 * the same name by [Normalizer], as the store does, and returns its path `skills/<name>/routine.json`, and [signatures]
 * counts each signature's runs.
 */
class FakeRoutineWrites : RoutineWrites {
    val routines = mutableListOf<Routine>()
    val signatures = mutableMapOf<String, Int>()

    override suspend fun approved(): List<Routine> = routines.toList()

    override suspend fun save(routine: Routine): String {
        routines.removeAll { Normalizer.normalize(it.name) == Normalizer.normalize(routine.name) }
        routines += routine
        return "skills/${routine.name.lowercase().replace(' ', '-')}/routine.json"
    }

    override suspend fun countSignature(signature: String): Int = (signatures.getOrDefault(signature, 0) + 1).also { signatures[signature] = it }

    override fun toString(): String = "FakeRoutineWrites(routines=${routines.size}, signatures=${signatures.size})"
}
