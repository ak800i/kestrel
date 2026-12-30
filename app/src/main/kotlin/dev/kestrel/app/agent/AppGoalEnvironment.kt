package dev.kestrel.app.agent

import android.content.Context
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import dev.kestrel.agent.AgentPorts
import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.guidance.NoGuidance
import dev.kestrel.agent.guidance.RoutineWrites
import dev.kestrel.agent.port.Badge
import dev.kestrel.agent.port.EyesPort
import dev.kestrel.agent.port.NoEyes
import dev.kestrel.agent.port.NoRecentContacts
import dev.kestrel.agent.port.NoScreenshotConsent
import dev.kestrel.agent.port.RequestRecorder
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.commands.AndroidDialer
import dev.kestrel.app.conversation.TouchWatch
import dev.kestrel.app.customization.CustomizationSpace
import dev.kestrel.app.customization.RoundCustomizations
import dev.kestrel.app.customization.TestModeOverride
import dev.kestrel.conversation.goal.GoalEnvironment
import dev.kestrel.conversation.goal.RoundGuidance
import dev.kestrel.conversation.goal.RoundSetup
import dev.kestrel.conversation.goal.RoundStart
import dev.kestrel.datatools.AndroidDataPort
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.EmergencyGuard
import dev.kestrel.safety.EmergencyNumbers
import dev.kestrel.screen.ScreenSession
import dev.kestrel.screen.act.Touch
import dev.kestrel.screen.act.TouchOrigin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * What each round of a goal needs from Kestrel's phone (design D1, D2, D12, D13, D16 and D19 of sub-project 5; design
 * 5.5 and 7.1 of sub-project 7). A round of a goal needs Kestrel's accessibility service and the touch watcher: without
 * the service it cannot start, and when the watcher's window cannot be added it does not run; both end the goal as
 * [EndReason.NO_SCREEN]. "Save that as" ([RoundGuidance.Routine]) needs only the model and the routines. [models]
 * chooses the model, and a round without one ends as [EndReason.NO_PROFILE]; [goneModel] is the sentence for a model that its provider no longer has. The settings come from the encrypted store
 * when the round starts, and Android's All-files access is asked anew ([roundFiles], D56): the mode, test mode and the owner's names, the agent-free apps with the owner's changes,
 * Android's emergency-number check and the phone apps with the default one. A round of a goal forgets the call
 * backstop's last action, gives the backstop every action of its own ([CallBackstop.acted]), its owner port is
 * [GoalOwner] over the conversation's, and its goal is [WatchedGoal], which starts the watcher again after a screen
 * turn that waited. [eyes] and the badge functions are read at each round, because plan 5C sets them. Release closes
 * the round's web access ([webAccess]), stops the watcher and drops the round's media items and web pages. A goal's round reads the customizations, the found contacts, the
 * screenshot approvals and the safety overrides of its context's space ([customizations]; spec 22.5.2 and 22.9.1);
 * "save that as" writes the routine to the routines of the saved goal's context, which its start's
 * [RoundGuidance.Routine] names (plan 8F).
 */
internal class AppGoalEnvironment(
    private val context: Context,
    private val session: () -> ScreenSession?,
    private val settings: SettingsStore,
    private val customizations: RoundCustomizations,
    private val appendLog: suspend (ActivityEvent) -> Unit,
    private val models: RoundModels,
    private val goneModel: () -> String?,
    private val watcher: TouchWatch,
    private val backstop: CallBackstop,
    private val eyes: () -> EyesPort,
    private val showBadges: suspend (ScreenSession, List<Badge>) -> Unit,
    private val hideBadges: suspend (ScreenSession) -> Unit,
    private val webAccess: WebAccess,
    private val roundFiles: RoundFiles,
    private val knownNames: suspend () -> Set<String>,
    private val debuggable: Boolean,
    private val scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit,
    private val newId: (Int) -> String = ::taskId,
) : GoalEnvironment {
    private val apps = AndroidApps(context)

    /**
     * Debug builds only: what the debug hooks read of each round (plan 6B-basefix), which they install with [witnesses].
     * Null in a release build, which records nothing that only the hooks read.
     */
    @Volatile
    internal var evidences: RoundEvidences? = null

    /** Debug builds only: the self-chat aliases that the hook `agent-settings` set (design D18); empty otherwise. */
    @Volatile
    internal var selfChatAliases: Map<String, String> = emptyMap()

    /**
     * Debug builds only: makes the witness of each round from its input's options (plan 6B-basefix), which the debug
     * hooks install. Null in a release build, whose rounds get [TaskWitness.NONE].
     */
    @Volatile
    internal var witnesses: ((options: Map<String, String>) -> TaskWitness)? = null

    /**
     * Debug builds only: prepares every round in place of the phone's ports and words its end, as the A71 session's
     * `voice-task` does (plan 2E's stand-in task, design 14.4 of sub-project 7). Null otherwise.
     */
    @Volatile
    internal var standIn: GoalEnvironment? = null

    /**
     * Debug builds only: how a benchmark session's rounds run (plan 9B), which the debug hooks install: whether a round
     * lifts test mode, the command's own limits and the gate of its screen actions. Null in a release build.
     */
    @Volatile
    internal var benchmark: BenchmarkRounds? = null

    // The provider of the newest round, which names it in an error's sentence.
    @Volatile
    private var provider = ""

    override suspend fun prepare(start: RoundStart): RoundSetup {
        standIn?.let { return it.prepare(start) }
        return when (val guidance = start.guidance) {
            RoundGuidance.PinFirst -> goal(start, null)
            is RoundGuidance.Pinned -> goal(start, guidance.pin)
            is RoundGuidance.Routine -> customizations.routine(guidance.context) { space -> routine(start, space) }
        }
    }

    // A goal's round in its context's space ([RoundCustomizations.goal]), which pins a command's first round only once
    // nothing here can refuse it any more.
    private suspend fun goal(start: RoundStart, pin: GuidancePin?): RoundSetup {
        // Kestrel's accessibility service first, as the task path checked it before plan 7D: without it no model is
        // chosen, so the owner hears at once that the service is off, also in a test build without a script.
        val screen = session() ?: return RoundSetup.Refused(AgentTexts.couldNotStart(AgentTexts.NO_SERVICE), EndReason.NO_SCREEN)
        return customizations.goal(pin, start.options) { space -> prepared(start, screen, space) }
    }

    // Everything of a goal's round but its pin, in [space]: the model, the space's found contacts, screenshot approvals and
    // overrides, the data tools,
    // the names and the touch watcher.
    private suspend fun prepared(start: RoundStart, screen: ScreenSession, space: CustomizationSpace): RoundCustomizations.Preparation {
        val model = when (val choice = choose(start, space)) {
            is RoundModels.Choice.Refused -> return RoundCustomizations.Preparation.Refused(RoundSetup.Refused(choice.sentence, choice.end))
            is RoundModels.Choice.Model -> choice.port
        }
        val overrides = space.overrides()
        val chosen = overrides.applied(agentSettings(), space.context)
        val search = WebAccess.search(chosen, model)
        val agentSettings = chosen.copy(webSearch = search != null)
        // Plan 9B: a benchmark session's round, which only a debug build's hooks open, by their rules (BenchmarkRounds).
        val bench = benchmark?.takeIf { overrides.benchmark }
        if (bench?.refused(start.options, space.context) == true) {
            return RoundCustomizations.Preparation.Refused(RoundSetup.Refused(AgentTexts.ACTION_DROPPED, EndReason.CANCELLED))
        }
        val testModeLifted = overrides.testMode == TestModeOverride.OFF && bench?.liftsTestMode(start.options, space.context) == true
        val limits = bench?.limits(start.options)
        val gate = bench?.actions(start.options, space.context)
        val requests = bench?.requests(start.options, space.context) ?: RequestRecorder.NONE
        val taskId = newId(start.command)
        val log = LogTaskLog(taskId, appendLog, report)
        backstop.forget()
        val witness = witnesses?.invoke(start.options) ?: TaskWitness.NONE
        witness.settings(agentSettings)
        val round = evidences?.start(start.command, witness)
        val web = webAccess.round(Capabilities.of(agentSettings), taskId, search)
        val data = witness.watch(AndroidDataPort(context, agentSettings.agentFree::isAgentFree, web?.tool, roundFiles.round(agentSettings, overrides.filesFolder(space.context))))
        // Read before the watcher starts, so that a failed read leaves no watcher on the screen.
        val names = knownNames()
        if (!startWatcherOrStop(screen::startTouchWatcher, screen::stopTouchWatcher)) {
            return RoundCustomizations.Preparation.Refused(RoundSetup.Refused(AgentTexts.NO_WATCHER, EndReason.NO_SCREEN))
        }
        val seen = screen.touches.onEach { touch ->
            round?.classified(touch)
            if (touch.owner) round?.touched(signal = touch.origin == TouchOrigin.SIGNAL)
        }
        val touches = ownersTouches(seen, scope) { touch ->
            if (touch.origin != TouchOrigin.FINGER) log.write(TaskLog.Kind.ACTION, "owner's touch without a finger: ${touch.origin}")
        }
        val release: suspend () -> Unit = { releaseRound(web, screen::stopTouchWatcher, data::forgetTask) }
        // Last, so that nothing can end the preparation before the release that closes it exists.
        web?.open()
        return RoundCustomizations.Preparation.Pending(release) { pin, guidance ->
            witness.pinned(pin)
            val ports = AgentPorts(
                AppScreenPort.create(session, context.packageManager, showBadges, hideBadges, backstop::acted, gate),
                eyes(),
                data,
                GoalOwner(start.owner, watcher, witness),
                model,
                apps,
                space.contacts,
                space.screenshots,
                log,
                AndroidAgentClock(context),
                WatchedGoal(start.goal, watcher),
                start.history,
                guidance,
                requests,
                space.clockPolicy,
            )
            RoundSetup.Ready(
                ports, agentSettings, taskId, names, touches, asksAfterReport = !debuggable, context = space.context, pin = pin,
                testModeLifted = testModeLifted, limits = limits, release = release,
            )
        }
    }

    // "Save that as" (design D23 of sub-project 5): a routine's round needs only the model and routines of the space of
    // the saved goal's context (plan 8F); it runs no task, so it keeps no contact and approves no screenshot.
    private suspend fun routine(start: RoundStart, space: CustomizationSpace): RoundSetup {
        val model = when (val choice = choose(start, space)) {
            is RoundModels.Choice.Refused -> return RoundSetup.Refused(choice.sentence, choice.end)
            is RoundModels.Choice.Model -> choice.port
        }
        val agentSettings = agentSettings()
        val taskId = newId(start.command)
        val log = LogTaskLog(taskId, appendLog, report)
        val data = AndroidDataPort(context, agentSettings.agentFree::isAgentFree)
        val screen = AppScreenPort.create(session, context.packageManager, showBadges, hideBadges, acted = {})
        val ports = AgentPorts(
            screen, NoEyes, data, start.owner, model, apps, NoRecentContacts, NoScreenshotConsent, log, AndroidAgentClock(context), start.goal, start.history,
            RoutinesOnly(space.routineWrites), clockPolicy = space.clockPolicy,
        )
        return RoundSetup.Ready(ports, agentSettings, taskId, emptySet(), emptyFlow(), asksAfterReport = false, context = space.context, pin = null) {}
    }

    // The round's model for the conversation's choice (spec 22.2.6), whose provider names it in an error's sentence.
    private suspend fun choose(start: RoundStart, space: CustomizationSpace): RoundModels.Choice =
        models.choose(start.options, start.model, space.scriptedModel).also { choice -> if (choice is RoundModels.Choice.Model) provider = choice.port.model.providerName }

    override fun sentence(report: TaskReport): String = standIn?.sentence(report) ?: AgentTexts.sentence(report, provider, goneModel())

    override fun commandEnded(pin: GuidancePin) = customizations.ended(pin)

    private suspend fun agentSettings(): AgentSettings {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val phoneApp = context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        return settings.agentSettings(roundFiles::allowed).copy(
            emergency = EmergencyNumbers { digits -> AndroidDialer.emergency(telephony, digits) },
            phonePackages = EmergencyGuard.PHONE_PACKAGES + listOfNotNull(phoneApp),
            selfChatAliases = selfChatAliases,
        )
    }

    override fun toString(): String = "AppGoalEnvironment"

    companion object {
        /** `task-<n>-<8 hexadecimal characters>` (design D25 of sub-project 5), for the logs of command n's round. */
        fun taskId(command: Int): String = "task-$command-%08x".format(Random.nextInt())
    }
}

/**
 * The owner's settings for the agent as they are stored now, which each round reads when it starts, with what [allFiles]
 * says of Android's All-files access then: Kestrel stores no switch of its own for it (D56).
 */
internal suspend fun SettingsStore.agentSettings(allFiles: () -> Boolean): AgentSettings {
    val changes = get(SettingKeys.AGENT_FREE_APPS)
    val advanced = get(SettingKeys.ADVANCED)
    return AgentSettings(
        safety = get(SettingKeys.SAFETY),
        agentFree = AgentFreeApps(changes.added.toSet(), changes.removed.toSet()),
        datamarking = advanced.marking,
        dataTools = advanced.dataTools,
        network = get(SettingKeys.NETWORK_ACCESS),
        allFiles = allFiles(),
    )
}

/**
 * The guidance of "save that as" (plan 8F): no customization to read, only the [routineWrites] of the saved goal's
 * context, through which `RoutineMaker` saves.
 */
private class RoutinesOnly(override val routineWrites: RoutineWrites) : GuidancePort by NoGuidance {
    override fun toString(): String = "RoutinesOnly($routineWrites)"
}

/**
 * Starts the touch watcher (design D19 of sub-project 5). When [start] throws, also when the round is cancelled after the
 * watcher's window was added, [stop] removes the window again before the exception goes on, because no release would.
 */
internal suspend fun startWatcherOrStop(start: suspend () -> Boolean, stop: suspend () -> Unit): Boolean = try {
    start()
} catch (e: Throwable) {
    withContext(NonCancellable) { stop() }
    throw e
}

/**
 * The owner's touches among [touches], each given on at once, because it pauses the goal. Only then [log] writes about it,
 * in [scope]: a slow write never holds up the pause, and the end of the round, which the touch brings, never loses it.
 */
internal fun ownersTouches(touches: Flow<Touch>, scope: CoroutineScope, log: suspend (Touch) -> Unit): Flow<Unit> = flow {
    touches.collect { touch ->
        if (!touch.owner) return@collect
        try {
            emit(Unit)
        } finally {
            scope.launch { log(touch) }
        }
    }
}
