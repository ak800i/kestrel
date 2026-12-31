package dev.kestrel.app.agent

import android.content.pm.PackageManager
import android.os.SystemClock
import dev.kestrel.agent.port.ActionGate
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.Badge
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.LaunchShown
import dev.kestrel.agent.port.Press
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.ScreenPort
import dev.kestrel.datatools.IntentSpecs
import dev.kestrel.safety.TextPlace
import dev.kestrel.screen.ScreenSession
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.act.GesturePaths
import dev.kestrel.screen.act.GlobalAction
import dev.kestrel.screen.act.PressDispatch
import dev.kestrel.screen.act.PressPolicy
import dev.kestrel.screen.act.ScrollDirection
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The screen as the agent sees and moves it (design D1, D8, D11 and D32 items 27 and 29 of sub-project 5), through the
 * screen session that is connected when each step runs ([session]). Each action checks the element against what the
 * observation showed ([AgentScreenChecks.expected]) and presses as [Press] says; an uncertain press is reported as such.
 * Every launch is a `CheckedLaunch` of the agent's launch check: an app opens through `ScreenActions.openApp`, and an
 * intent through `openIntent` after `IntentSpecs.toIntent`; Android lets Kestrel's accessibility service start both
 * from the background. After every action, also a failed one, [acted] tells the call backstop (D13). While the
 * confirmation card shows, the port waits until it has gone before it reads or acts (D8). The numbers of look_closer go
 * through [showBadges] and [hideBadges], which plan 5C sets. A debug build's benchmark session gives the port its [benchmark]
 * gate, which checks each action right before it is dispatched and drops one that it refuses unperformed (plan 9B, R3-2).
 */
internal class AppScreenPort private constructor(
    private val session: () -> ScreenSession?,
    private val packageManager: PackageManager,
    private val showBadges: suspend (ScreenSession, List<Badge>) -> Unit,
    private val hideBadges: suspend (ScreenSession) -> Unit,
    private val acted: () -> Unit,
    private val benchmark: BenchmarkActionGate?,
) : ScreenPort {
    override suspend fun snapshot(): ScreenSnapshot? {
        val screen = session() ?: return null
        afterCard(screen)
        return screen.snapshots.current().snapshot
    }

    override suspend fun reread(): ScreenSnapshot? = session()?.snapshots?.reread()?.snapshot

    override suspend fun watchScreen(block: suspend (StateFlow<Long>) -> Unit): Boolean {
        val screen = session() ?: return false
        return screen.watchScreen(block) && session() === screen
    }

    override suspend fun act(action: ScreenAction): ActionOutcome {
        val screen = session() ?: return ActionOutcome(done = false, reason = AgentTexts.NO_SERVICE)
        afterCard(screen)
        return run(screen, action, null)
    }

    /**
     * [action] through [gate], which decides after the wait for the confirmation card, and whose last check a tap or long
     * press asks again right before Android gets it ([LastCheck]): a press that the check refuses there hands nothing over.
     */
    override suspend fun act(action: ScreenAction, gate: ActionGate): ActionOutcome {
        val screen = session() ?: return ActionOutcome(done = false, reason = AgentTexts.NO_SERVICE)
        afterCard(screen)
        return gate.through { allows ->
            if (!allows()) return@through ActionGate.refused()
            val check = LastCheck(allows)
            try {
                run(screen, action, check)
            } catch (_: LastCheck.Refused) {
                if (check.attempts > 0) outcome(ActionResult.UNCERTAIN) else ActionGate.refused()
            }
        } ?: ActionGate.refused()
    }

    private suspend fun run(screen: ScreenSession, action: ScreenAction, dispatch: PressDispatch?): ActionOutcome {
        if (benchmark != null && !benchmark.allows(action)) return ActionOutcome(done = false, reason = AgentTexts.ACTION_DROPPED)
        val result = try {
            perform(screen, action, dispatch)
        } finally {
            benchmark?.ended(action)
            acted()
        }
        return outcome(result)
    }

    /** A press's hand-over to Android that [allows] may still stop, by throwing [Refused] before anything is handed over. */
    private class LastCheck(private val allows: () -> Boolean) : PressDispatch {
        var attempts = 0
            private set

        class Refused : RuntimeException("The gate refused the press at its hand-over.")

        override fun dispatching() {
            if (!allows()) throw Refused()
            attempts++
        }

        override fun notDispatched() {
            attempts--
        }
    }

    override suspend fun takesLineBreaks(key: String, expect: Expect): Boolean = withContext(Dispatchers.IO) {
        val screen = session() ?: return@withContext true
        afterCard(screen)
        screen.text.takesLineBreaks(key, AgentScreenChecks.expected(expect))
    }

    override suspend fun resolve(intent: IntentSpec): String? = withContext(Dispatchers.IO) { IntentSpecs.resolve(packageManager, intent) }

    override suspend fun handlers(intent: IntentSpec): Set<String> = withContext(Dispatchers.IO) { IntentSpecs.handlers(packageManager, intent) }

    override suspend fun showBadges(badges: List<Badge>) {
        session()?.let { showBadges(it, badges) }
    }

    override suspend fun hideBadges() {
        session()?.let { hideBadges(it) }
    }

    override suspend fun waitForFront(packageName: String?, millis: Long, before: String?): Boolean =
        waitFor(millis) { AgentScreenChecks.inFront(it, packageName, before) }

    override suspend fun waitForOpened(packageName: String?, millis: Long, before: ScreenSnapshot): LaunchShown {
        val screen = session() ?: return LaunchShown.NOT_SHOWN
        return AgentScreenChecks.awaitLaunch(packageName, millis, before, POLL_MILLIS, SystemClock::uptimeMillis) { screen.snapshots.current().snapshot }
    }

    private suspend fun waitFor(millis: Long, shown: (ScreenSnapshot) -> Boolean): Boolean {
        val screen = session() ?: return false
        return withTimeoutOrNull(millis) {
            while (!shown(screen.snapshots.current().snapshot)) delay(POLL_MILLIS)
            true
        } ?: false
    }

    private suspend fun perform(screen: ScreenSession, action: ScreenAction, dispatch: PressDispatch?): ActionResult {
        val actions = screen.actions
        return when (action) {
            is ScreenAction.Tap -> actions.tap(action.key, AgentScreenChecks.expected(action.expect), policy(action.press), action.guard, dispatch)
            is ScreenAction.LongPress -> actions.longPress(action.key, AgentScreenChecks.expected(action.expect), policy(action.press), action.guard, dispatch)
            is ScreenAction.TapAt -> actions.tapAt(action.x, action.y, dispatch)
            is ScreenAction.TapCell -> actions.tapCell(action.key, AgentScreenChecks.expected(action.expect), dispatch)
            is ScreenAction.SetText -> withContext(Dispatchers.IO) {
                val expected = AgentScreenChecks.expected(action.expect)
                when (action.place) {
                    TextPlace.WHOLE -> screen.text.setText(action.key, action.text, action.held, expected, dispatch)
                    TextPlace.START, TextPlace.END -> screen.text.insert(action.key, action.place == TextPlace.START, action.text, action.held, dispatch, expected)
                }
            }
            is ScreenAction.Scroll -> actions.scroll(direction(action.direction), action.key, action.expect?.let(AgentScreenChecks::expected), action.measure, action.fling)
            is ScreenAction.Swipe -> swipe(screen, action, dispatch)
            is ScreenAction.Slide -> slide(screen, action)
            is ScreenAction.SetSlider -> actions.setSlider(action.key, action.percent, AgentScreenChecks.expected(action.expect), dispatch)
            is ScreenAction.Global -> actions.global(if (action.kind == GlobalKind.BACK) GlobalAction.BACK else GlobalAction.HOME)
            is ScreenAction.Launch -> when (val opens = action.launch.opens) {
                is CheckedLaunch.Opens.App -> actions.openApp(opens.packageName)
                is CheckedLaunch.Opens.Activity -> actions.openIntent(IntentSpecs.toIntent(opens.intent), dispatch)
            }
        }
    }

    // One complete stroke (D32 item 29) from the centre of the element or of the app window, a third of the screen in
    // the finger's direction, as the instant command "swipe up" goes.
    private suspend fun swipe(screen: ScreenSession, action: ScreenAction.Swipe, dispatch: PressDispatch?): ActionResult {
        val snapshot = screen.snapshots.current().snapshot
        val element = action.key?.let { snapshot.element(it) ?: return ActionResult.CHANGED }
        if (element != null && action.expect?.let { !AgentScreenChecks.expected(it)(element) } == true) return ActionResult.CHANGED
        val bounds = screen.screenBounds
        val area = AgentScreenChecks.swipeArea(snapshot, action.key, bounds) ?: return ActionResult.CHANGED
        val line = GesturePaths.limit(bounds, area.centerX, area.centerY, direction(action.direction)) ?: return OFF_SCREEN
        return screen.actions.swipe(line.fromX, line.fromY, line.toX, line.toY, dispatch)
    }

    // A slide of a list by half its visible height or width, without a fling (plan 9C, Task 16).
    private suspend fun slide(screen: ScreenSession, action: ScreenAction.Slide): ActionResult {
        val element = screen.snapshots.current().snapshot.element(action.key) ?: return ActionResult.CHANGED
        if (action.expect?.let { !AgentScreenChecks.expected(it)(element) } == true) return ActionResult.CHANGED
        val bounds = element.bounds.intersect(screen.screenBounds) ?: return OFF_SCREEN
        val line = GesturePaths.slide(bounds, direction(action.direction)) ?: return OFF_SCREEN
        return screen.actions.slide(line.fromX, line.fromY, line.toX, line.toY)
    }

    // Design D8: after a confirmation, the card's window must be gone before the screen is read or acted on.
    private suspend fun afterCard(screen: ScreenSession) {
        if (!screen.cardShowing) return
        withTimeoutOrNull(CARD_MILLIS) { while (screen.cardShowing) delay(POLL_MILLIS) }
    }

    override fun toString(): String = "AppScreenPort(connected=${session() != null})"

    companion object {
        const val POLL_MILLIS = 100L
        const val CARD_MILLIS = 2_000L
        private val OFF_SCREEN = ActionResult.Failed("The point is outside the screen.")

        /** The agent's screen, whose actions each have one quiet budget ([QuietBudgetPort]). */
        fun create(
            session: () -> ScreenSession?,
            packageManager: PackageManager,
            showBadges: suspend (ScreenSession, List<Badge>) -> Unit,
            hideBadges: suspend (ScreenSession) -> Unit,
            acted: () -> Unit,
            benchmark: BenchmarkActionGate? = null,
        ): ScreenPort = QuietBudgetPort(AppScreenPort(session, packageManager, showBadges, hideBadges, acted, benchmark))

        fun policy(press: Press): PressPolicy = when (press) {
            Press.ONCE -> PressPolicy.ONCE
            Press.VERIFIED -> PressPolicy.VERIFIED
        }

        fun direction(direction: Direction): ScrollDirection = when (direction) {
            Direction.UP -> ScrollDirection.UP
            Direction.DOWN -> ScrollDirection.DOWN
            Direction.LEFT -> ScrollDirection.LEFT
            Direction.RIGHT -> ScrollDirection.RIGHT
        }

        /**
         * What the agent learns of an action: a failure with its fixed sentence, and an uncertain press as done and
         * uncertain, because plan 5A's `ScreenSteps` reads `uncertain` only on an outcome that is done. It then judges the
         * press by the screen, and the next press of a send needs a new yes (design D32 item 29 of sub-project 5).
         */
        fun outcome(result: ActionResult): ActionOutcome = when (result) {
            is ActionResult.Done -> ActionOutcome(done = true, method = result.method.name.lowercase(), measured = result.measured)
            ActionResult.UNCERTAIN -> ActionOutcome(done = true, uncertain = true)
            is ActionResult.Failed -> ActionOutcome(done = false, reason = result.reason, untouched = result.untouched)
        }
    }
}
