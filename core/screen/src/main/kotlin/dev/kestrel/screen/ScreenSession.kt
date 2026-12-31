package dev.kestrel.screen

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.kestrel.screen.act.GestureRunner
import dev.kestrel.screen.act.OwnActions
import dev.kestrel.screen.act.OwnerSignal
import dev.kestrel.screen.act.ScreenActions
import dev.kestrel.screen.act.SystemControls
import dev.kestrel.screen.act.TextEditor
import dev.kestrel.screen.act.Touch
import dev.kestrel.screen.act.TouchBranch
import dev.kestrel.screen.act.TouchSource
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.overlay.Badge
import dev.kestrel.screen.overlay.CardEnd
import dev.kestrel.screen.overlay.CardQuestion
import dev.kestrel.screen.overlay.FeedbackBar
import dev.kestrel.screen.overlay.Grid
import dev.kestrel.screen.overlay.GridOverlay
import dev.kestrel.screen.overlay.LabelsOverlay
import dev.kestrel.screen.overlay.Numbering
import dev.kestrel.screen.overlay.NumbersMode
import dev.kestrel.screen.overlay.NumbersOverlay
import dev.kestrel.screen.overlay.OverlayHost
import dev.kestrel.screen.overlay.QuestionCard
import dev.kestrel.screen.overlay.TouchWatcher
import dev.kestrel.screen.read.LiveSnapshot
import dev.kestrel.screen.read.PlaceCheck
import dev.kestrel.screen.read.RestingPlace
import dev.kestrel.screen.read.ScreenChangeTracker
import dev.kestrel.screen.read.ScreenEvents
import dev.kestrel.screen.read.ScreenReader
import dev.kestrel.screen.read.SnapshotCache
import dev.kestrel.screen.read.WindowChange
import dev.kestrel.screen.read.WindowEvents
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

/**
 * Kestrel's screen layer while its accessibility service is connected (design spec, section 9). [errors] handles the
 * failures of the session's background work, and it may write only class names and stack frames (design spec, section
 * 13.5).
 */
class ScreenSession(service: AccessibilityService, private val errors: CoroutineExceptionHandler) {
    private val reader = ScreenReader(service)
    private val windowEvents = WindowEvents(service.packageName, OverlayHost.ROOT_CLASS)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + errors)
    private val overlays = OverlayHost(service)
    private val numbers = NumbersOverlay(overlays)
    private val labels = LabelsOverlay(overlays)
    private val gridOverlay = GridOverlay(overlays)
    private val feedback = FeedbackBar(overlays)
    private val card = QuestionCard(overlays, scope)

    // Android calls the accessibility service's callbacks on the main thread, so a message posted there runs after every
    // event that had reached Kestrel before it: the tracker drains them through it before it calls the screen quiet.
    private val mainThread = Handler(Looper.getMainLooper())
    internal val tracker = ScreenChangeTracker(drainEvents = ::drainMainThread, clock = SystemClock::uptimeMillis)
    internal val gestures = GestureRunner(service)

    /** Kestrel's own actions, which the touch watcher tells from the owner's finger (design D19 of sub-project 5). */
    private val ownActions = OwnActions(SystemClock::uptimeMillis, Build.VERSION.SDK_INT)
    private val watcher = TouchWatcher(overlays, gestures, ownActions)

    private val builds = AtomicInteger()
    private val buildMillis = AtomicLong()
    private val textBoxRequests = AtomicLong()
    private val textBoxMillis = AtomicLong()

    /**
     * The current snapshot. A new one is built only after the screen has changed, and after an event of another app's
     * window only once the window has stopped moving (design spec, section 9.2).
     */
    val snapshots = SnapshotCache(
        tracker,
        object : PlaceCheck<LiveSnapshot> {
            override suspend fun inPlace(value: LiveSnapshot, windows: Set<Int>) =
                withContext(Dispatchers.IO) { reader.inPlace(value, windows) }

            override fun mayBeMidway(value: LiveSnapshot, window: Int) = value.mayBeMidway(window, overlays.restingPlace())

            override fun betweenScreens(value: LiveSnapshot) = value.betweenScreens

            override suspend fun screenListed() = withContext(Dispatchers.IO) { reader.screenListed() }

            override fun forget() = reader.forget()
        },
        loading = LiveSnapshot::loading,
    ) {
        val started = SystemClock.elapsedRealtime()
        withContext(Dispatchers.IO) { reader.read() }.also {
            builds.incrementAndGet()
            buildMillis.addAndGet(SystemClock.elapsedRealtime() - started)
            textBoxRequests.addAndGet(it.textBoxes.requests.toLong())
            textBoxMillis.addAndGet(it.textBoxes.millis)
        }
    }

    /**
     * How many snapshots this session has built, and how long the builds took in all, so that the A71 session can
     * measure what [keepFresh] costs (design spec, section 8.3).
     */
    val snapshotBuilds: Int get() = builds.get()
    val snapshotMillis: Long get() = buildMillis.get()

    /** How many text boxes the builds asked the apps for, and how long that took in all (spec 12.6), within [snapshotMillis]. */
    val snapshotTextBoxes: Long get() = textBoxRequests.get()
    val snapshotTextBoxMillis: Long get() = textBoxMillis.get()

    val actions = ScreenActions(service, snapshots, gestures, tracker, ownActions) { cardCover() }

    /** Edits text fields, for the agent and for the text commands (design spec, section 9.7). */
    val text = TextEditor(service, snapshots, ownActions) { cardCover() != null }

    /** Starts activities and system actions, switches apps and pans the magnification (design spec, section 9.3). */
    val system = SystemControls(service, snapshots, tracker)

    private val whichOne = MutableStateFlow(false)

    /** Whether "Which one?" numbers show. They go when the screen content changes. */
    val whichOneShown: StateFlow<Boolean> = whichOne.asStateFlow()

    // These fields change only on the main thread.

    /** Set while "show numbers" is on: the numbers then follow the screen. "Which one?" leaves it set. */
    private var numbersMode: NumbersMode? = null

    /** The screen content when the labels appeared. They go when it changes. */
    private var labelsShownOn: List<Pair<String, IntRect>>? = null

    /** The screen content when the "Which one?" numbers appeared. They go when it changes. */
    private var whichOneShownOn: List<Pair<String, IntRect>>? = null

    /** The numbers on the screen now, for commands such as "tap 5". */
    val numberBadges: List<Badge> get() = numbers.badges

    @Volatile
    private var numbersChanged = 0L

    /**
     * When the numbers on the screen or the grid's squares last changed, in `SystemClock.uptimeMillis()`, or 0 when they
     * never did. A number that the owner began to say before then may name another element (design spec, section 9.4).
     */
    val numbersChangedAt: Long get() = numbersChanged

    val labelsShowing: Boolean get() = labels.isShowing

    /** The grid on the screen now, or null. "Tap 5" taps the centre of the grid's cell 5. */
    val grid: Grid? get() = gridOverlay.grid

    /** The whole screen in pixels, for the swipes and pinches that the owner names (design spec, section 9.3). */
    val screenBounds: IntRect get() = overlays.screenBounds()

    /** Where Android rests an app's window on the screen now, which the place check reads (design spec, section 9.2). */
    val restingPlace: RestingPlace get() = overlays.restingPlace()

    /** The feedback bar's text now, or null while the bar is hidden. */
    val feedbackText: String? get() = feedback.text

    /** Emits when the owner touches the screen while the touch watcher runs (design spec, section 14.1). */
    val ownerTouches: SharedFlow<Unit> get() = watcher.ownerTouches

    private val settledScreens = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Emits after each snapshot that the session built for a settled change of the screen (design spec, section 9.2),
     * while [keepFresh], the numbers, the labels or "Which one?" make it follow the screen; `:app` reads the focus of a
     * standing "Ask Kestrel?" offer again then (section 22.7.2).
     */
    val settled: SharedFlow<Unit> = settledScreens.asSharedFlow()

    /**
     * While true, the session builds a snapshot after each settled change of the screen, so that `snapshots.latest()`
     * stays current for the boost words of each utterance (design spec, section 8.3). AppGraph sets it while a voice
     * session is open and Kestrel listens with the screen on and the phone unlocked. Any thread may set it.
     */
    @Volatile
    var keepFresh: Boolean = false
        set(value) {
            val starts = value && !field
            field = value
            // The newest snapshot may be old by now, so the first one is built at once.
            if (starts) scope.launch { snapshots.current() }
        }

    init {
        scope.launch {
            // collect, not collectLatest: on a screen that changes all the time, such as a stopwatch, collectLatest would
            // cancel every check before it ran. The version is a state, so the check after a slow one sees the latest
            // version, and the snapshot cache waits until the screen is quiet, but never longer than the 3 s of a
            // QuietBudget of its own, because the watcher is not part of a command.
            tracker.version.collect {
                if (!keepFresh && numbersMode == null && labelsShownOn == null && whichOneShownOn == null) return@collect
                // A failed check must not end the watcher, or the numbers and labels would stop following the screen.
                // The next screen change runs the next check.
                try {
                    onScreenSettled(snapshots.current().snapshot)
                    settledScreens.tryEmit(Unit)
                } catch (e: CancellationException) {
                    // Only the watcher's own cancellation ends it. A check that something inside it cancelled, such as
                    // a timeout, failed like any other check.
                    currentCoroutineContext().ensureActive()
                    errors.handleException(currentCoroutineContext(), e)
                } catch (e: Exception) {
                    errors.handleException(currentCoroutineContext(), e)
                }
            }
        }
    }

    /** Shows numbers on the actionable elements. They follow the screen until [hideNumbers] (design spec, section 9.4). */
    suspend fun showNumbers(mode: NumbersMode = NumbersMode.ALL) = withContext(Dispatchers.Main) {
        forgetAgentBadges()
        whichOneShownOn = null
        whichOne.value = false
        numbersMode = mode
        val snapshot = snapshots.current().snapshot
        changing { numbers.show(Numbering.forScreen(snapshot, mode)) }
    }

    /**
     * Shows numbers on the elements with [keys] only, for "Which one?". They go when the screen content changes, and
     * then the numbers of "show numbers" come back if it is on.
     */
    suspend fun showWhichOne(keys: Collection<String>) = withContext(Dispatchers.Main) {
        forgetAgentBadges()
        val snapshot = snapshots.current().snapshot
        whichOneShownOn = contentOf(snapshot)
        changing { numbers.show(Numbering.forCandidates(snapshot.elements.filter { it.key in keys })) }
        whichOne.value = true
    }

    /**
     * Removes the "Which one?" numbers of a command that has ended: the numbers of "show numbers" come back when it is
     * on, and otherwise the numbers go. Nothing changes when no "Which one?" numbers show. The numbers come back from the
     * newest snapshot, without waiting for a quiet screen: the screen watcher, which runs while numbers show, numbers the
     * screen again after its next change.
     */
    suspend fun endWhichOne() = withContext(Dispatchers.Main) {
        if (whichOneShownOn == null) return@withContext
        whichOneShownOn = null
        whichOne.value = false
        val mode = numbersMode
        if (mode == null) {
            changing { numbers.hide() }
        } else {
            val snapshot = (snapshots.latest() ?: snapshots.current()).snapshot
            changing { numbers.show(Numbering.forScreen(snapshot, mode)) }
        }
    }

    suspend fun hideNumbers() = withContext(Dispatchers.Main) {
        forgetAgentBadges()
        numbersMode = null
        whichOneShownOn = null
        whichOne.value = false
        changing { numbers.hide() }
    }

    /** Shows names next to the actionable elements until the screen content changes (design spec, section 9.4). */
    suspend fun showLabels() = withContext(Dispatchers.Main) {
        val snapshot = snapshots.current().snapshot
        labelsShownOn = contentOf(snapshot)
        labels.show(snapshot.elements.filter { it.isActionable })
    }

    suspend fun hideLabels() = withContext(Dispatchers.Main) {
        labelsShownOn = null
        labels.hide()
    }

    /** Shows [grid], by default one over the whole screen. "More squares" shows `grid.more()` (design spec, section 9.4). */
    suspend fun showGrid(grid: Grid? = null) = withContext(Dispatchers.Main) {
        changing { gridOverlay.show(grid ?: Grid.over(overlays.screenBounds())) }
    }

    suspend fun hideGrid() = withContext(Dispatchers.Main) { changing { gridOverlay.hide() } }

    /**
     * Ends "show numbers" and the "Which one?" numbers, and hides the labels and the grid, as when Kestrel stops listening
     * (design spec, section 9.4). The feedback bar stays.
     */
    suspend fun hideOverlays() = withContext(Dispatchers.Main) {
        forgetAgentBadges()
        numbersMode = null
        whichOneShownOn = null
        whichOne.value = false
        labelsShownOn = null
        labels.hide()
        changing {
            numbers.hide()
            gridOverlay.hide()
        }
    }

    /**
     * Shows [text] on the feedback bar, which fades after a few seconds (design spec, section 8.9). With [keep], the text
     * stays until [releaseFeedback] or the next text, as an instant command's question does.
     */
    suspend fun showFeedback(text: String, keep: Boolean = false) = withContext(Dispatchers.Main) { feedback.show(text, keep) }

    /** A kept text on the feedback bar fades from now on. */
    suspend fun releaseFeedback() = withContext(Dispatchers.Main) { feedback.release() }

    /**
     * Hides the feedback bar at once, also a kept text, as before a screenshot (design spec, Appendix A); the numbers, the
     * labels and the grid stay.
     */
    suspend fun hideFeedback() = withContext(Dispatchers.Main) { feedback.hide() }

    /**
     * Shows [question] on Kestrel's card and returns the owner's tap or number, stamped with what [stamp] gave at the
     * tap on the main thread (design 10.3 of sub-project 7; spec 12.4; plan 7F), or [CardEnd.Withdrawn] when another
     * question replaces the card, the session closes or no card can show; the card then goes at once. A caller that
     * also listens for the owner's voice, or that gives up after its wait, cancels this call, which removes the card.
     */
    suspend fun <S> ask(question: CardQuestion, stamp: () -> S): CardEnd<S> = withContext(Dispatchers.Main) {
        card.ask(question, stamp)
    }

    /**
     * Starts reporting the owner's touches in [ownerTouches], for example while a task runs, and returns whether the
     * watcher's window is on the screen; a task does not run without it (design D19 of sub-project 5).
     */
    suspend fun startTouchWatcher(): Boolean = withContext(Dispatchers.Main) { watcher.start() }

    suspend fun stopTouchWatcher() = withContext(Dispatchers.Main) { watcher.stop() }

    /** Requests a lit display only for this watch. A power-button press still switches it off. */
    suspend fun watchScreen(block: suspend (StateFlow<Long>) -> Unit): Boolean {
        var overlay: View? = null
        try {
            val shown = withContext(Dispatchers.Main.immediate) {
                val view = View(overlays.context)
                overlay = view
                val params = OverlayHost.fullScreen("Kestrel screen wait").apply {
                    width = 1
                    height = 1
                    flags = flags or LayoutParams.FLAG_KEEP_SCREEN_ON
                }
                overlays.show(view, params)
            }
            if (!shown) return false
            block(tracker.version)
            return true
        } finally {
            // A silent change that a poll saw must invalidate the snapshot used by the next action too.
            snapshots.invalidate()
            withContext(NonCancellable + Dispatchers.Main.immediate) { overlay?.let(overlays::hide) }
        }
    }

    // Returns once the main thread has handled every event that reached Kestrel before the call.
    private suspend fun drainMainThread() = suspendCancellableCoroutine { drained ->
        val handled = Runnable { drained.resume(Unit) }
        mainThread.post(handled)
        drained.invokeOnCancellation { mainThread.removeCallbacks(handled) }
    }

    /** Kestrel's accessibility service passes every event here. */
    fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) actions.onScroll(event)
        if (ScreenEvents.isNotification(event.eventType)) return
        val change = windowEvents.change(event.eventType, event.packageName, event.className, event.windowId, event.windowChanges, event.contentChangeTypes)
        val window = change != WindowChange.NONE
        if (window || ScreenEvents.changesScreen(event.eventType)) {
            tracker.onScreenChanged(
                if (window) event.windowId else null,
                pane = change == WindowChange.PANE,
                reaction = window || ScreenEvents.reacts(event.eventType),
            )
        }
        signalOwner(event)
    }

    /**
     * Removes the overlays and stops the session's work. The service calls it on the main thread when it disconnects.
     * It may be called more than once.
     */
    fun close() {
        scope.cancel()
        card.dismiss()
        // Each overlay's own hide() also clears its state, such as the numbers or the feedback bar's pending fade.
        numbers.hide()
        labels.hide()
        gridOverlay.hide()
        feedback.hide()
        watcher.stop()
        overlays.close()
    }

    private fun onScreenSettled(snapshot: ScreenSnapshot) {
        val content = contentOf(snapshot)
        if (labelsShownOn != null && content != labelsShownOn) {
            labelsShownOn = null
            labels.hide()
        }
        if (whichOneShownOn != null) {
            if (content == whichOneShownOn) return
            // The candidates belong to the screen on which "Which one?" was asked.
            whichOneShownOn = null
            whichOne.value = false
            if (numbersMode == null) changing { numbers.hide() }
        }
        numbersMode?.let { mode ->
            val badges = Numbering.forScreen(snapshot, mode)
            if (badges != numbers.badges) changing { numbers.show(badges) }
        }
    }

    /**
     * Runs [change] on the main thread, and notes the time when it changed which element a number names or the grid. A
     * badge that only moved does not count.
     */
    private inline fun changing(change: () -> Unit) {
        val badges = numbers.badges
        val grid = gridOverlay.grid
        change()
        if (!Numbering.sameNumbers(numbers.badges, badges) || gridOverlay.grid != grid) numbersChanged = SystemClock.uptimeMillis()
    }

    /** What the overlays depend on: the actionable elements and where they are. Kestrel's own overlays are not part of it. */
    private fun contentOf(snapshot: ScreenSnapshot) = snapshot.elements.filter { it.isActionable }.map { it.key to it.bounds }

    // sub-project 5B

    /**
     * How Kestrel finds the owner's touch on this device (design D19 of sub-project 5): on branch B, a click or a text
     * change that Kestrel did not cause also counts as the owner's touch. Any thread may set it; the debug hook
     * `agent-touch-source` stores it per device.
     */
    var touchSource: TouchSource
        get() = ownActions.source
        set(value) {
            ownActions.source = value
        }

    /** Performs [action] on [node] as Kestrel's own, for a caller that holds the node itself, and gives Android's answer. */
    fun perform(node: AccessibilityNodeInfo, action: Int): Boolean = ownActions.perform(node, action)

    /** Every touch that the watcher classified, Kestrel's own and the owner's, for D19's probe and the activity log. */
    val touches: SharedFlow<Touch> get() = watcher.all

    /**
     * Whether the question card is on the screen (design D8 and D32 item 20 of sub-project 5): `AppScreenPort` waits
     * until it is false before it reads the snapshot of a confirmed action. It stays true for one settle after the card
     * ended, while Android may still deliver a touch to the card's window ([dev.kestrel.screen.overlay.CardPresence]).
     */
    val cardShowing: Boolean get() = card.isShowing

    // The card's bounds while it shows, or the whole screen while Android has not laid it out yet.
    private fun cardCover(): IntRect? = if (card.isShowing) card.bounds ?: overlays.screenBounds() else null

    private val ownPackage: String = service.packageName

    /** Whether an input method's window is on the screen, as Kestrel's snapshots see it (WindowKind.INPUT_METHOD). */
    private val keyboardShown: () -> Boolean = { service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }

    /**
     * Branch B of D19: a click, or a text change while a keyboard shows, in another app's window that Kestrel did not
     * cause is the owner's touch. The log names each signal, and each text change that does not count because no
     * keyboard shows or its field has no focus ([OwnerSignal.logLine]), by its event type, app and view class, never its
     * text, so that a cancelled task shows its cause, and a task that went on after the owner typed shows why.
     */
    private fun signalOwner(event: AccessibilityEvent) {
        if (ownActions.source.branch != TouchBranch.B || !watcher.running) return
        val focused = { event.source?.isFocused == true }
        val verdict = OwnerSignal.judge(event.eventType, event.packageName?.toString(), ownPackage, ownActions.busy(), keyboardShown, focused)
        OwnerSignal.logLine(verdict, AccessibilityEvent.eventTypeToString(event.eventType), event.packageName?.toString(), event.className?.toString())
            ?.let { Log.i("KestrelTouch", it) }
        if (verdict == OwnerSignal.Verdict.OWNER) watcher.report(OwnActions.signal())
    }

    // sub-project 5C

    /** Screenshots of the app in front for the agent's look_closer (design D20 of sub-project 5). */
    val capture = dev.kestrel.screen.capture.ScreenCapture(service) { hideAllForCapture() }

    // The agent's numbers of look_closer's third step, and the mode of "show numbers" that they replaced.
    private var agentBadges = false
    private var modeBeforeBadges: NumbersMode? = null

    /**
     * Makes Kestrel's overlays transparent for a screenshot of the whole display and returns the handle that shows them
     * again, or null when Android did not draw them hidden within 500 ms (design D20 of sub-project 5). Call it on the
     * main thread, as its only caller [dev.kestrel.screen.capture.ScreenCapture.capture] does: a switch of dispatcher here
     * would run the hide in a scope of its own, and a cancellation that came as that scope ended would drop the handle
     * and leave every overlay shown later transparent.
     */
    suspend fun hideAllForCapture(): dev.kestrel.screen.overlay.HiddenOverlays? {
        check(Looper.getMainLooper().isCurrentThread) { "hideAllForCapture runs on the main thread" }
        return dev.kestrel.screen.overlay.HiddenOverlays.hide(overlays)
    }

    /**
     * Shows the agent's [badges] instead of Numbering's own until [hideBadges] (design D20 of sub-project 5); "show
     * numbers" pauses meanwhile and comes back afterwards, unless the owner's numbers changed meanwhile or Kestrel stopped
     * listening.
     */
    suspend fun showBadges(badges: List<Badge>) = withContext(Dispatchers.Main) {
        if (!agentBadges) {
            agentBadges = true
            modeBeforeBadges = numbersMode
        }
        numbersMode = null
        whichOneShownOn = null
        whichOne.value = false
        changing { numbers.show(badges) }
    }

    // The owner's or Listening's newer choice of numbers replaces the agent's numbers, so hideBadges must not undo it.
    private fun forgetAgentBadges() {
        agentBadges = false
        modeBeforeBadges = null
    }

    /** Removes the agent's numbers; the numbers of "show numbers" come back when it was on. Nothing else changes. */
    suspend fun hideBadges() = withContext(Dispatchers.Main) {
        if (!agentBadges) return@withContext
        agentBadges = false
        val mode = modeBeforeBadges
        modeBeforeBadges = null
        if (mode == null) changing { numbers.hide() } else showNumbers(mode)
    }
}
