package dev.kestrel.app.customization

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.guidance.MemoryWrites
import dev.kestrel.agent.guidance.RoutineWrites
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.port.RecentContacts
import dev.kestrel.agent.port.ScreenshotConsent
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.goal.RoundGuidance
import dev.kestrel.conversation.goal.RoundSetup
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Mode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicInteger

/**
 * What an evaluation session changes of the owner's safety settings, for its own rounds only (spec 22.9.3; plan 8C):
 * the safety mode, by its fixed word in [MODES], and the apps that it adds to the agent-free apps. A benchmark session
 * ([benchmark], plan 9B, which only a verified kestrel-aw opens) may also take screenshots of every app that the code
 * allows at all ([screenshots]), lift test mode's recipient rule for its own rounds ([testMode]; decision 6, which a round
 * applies only with the device's fresh attestation) and turn the data tools off ([dataTools]; decision 20); no other
 * session may. Any session may set its network access ([network], D55), so that a live test of the web tools leaves the
 * owner's choice as it is, and with [files] its rounds have the file tools, in the evaluation's own folder only
 * ([filesFolder]; D56). The owner's rounds use [NONE]. A session stores it in its own settings (Task 12), so its words are fixed.
 */
@Serializable
internal data class RoundOverrides(
    val mode: String? = null,
    val agentFreeAdded: List<String> = emptyList(),
    val benchmark: Boolean = false,
    val screenshots: ScreenshotScope = ScreenshotScope.ASKED,
    val testMode: TestModeOverride = TestModeOverride.KEEP,
    val dataTools: Boolean? = null,
    val routeLearning: RouteLearning? = null,
    val network: NetworkAccess? = null,
    val files: Boolean = false,
) {
    init {
        require(mode == null || mode in MODES) { "A mode is one of ${MODES.keys}" }
        require(benchmark || (screenshots == ScreenshotScope.ASKED && testMode == TestModeOverride.KEEP && dataTools == null && routeLearning == null)) {
            "Only a benchmark session changes screenshots, test mode or the data tools"
        }
    }

    /**
     * The folder of the phone's shared storage that the file tools of [context]'s rounds see as the whole of it, by its path
     * there, and null when they have none (D56): everything for the owner's rounds and for a benchmark session's, whose AVD
     * holds nothing of his; for any other session only [EVALUATION_FILES], and only with [files]. So no evaluation session
     * lists, reads or changes a file of the owner's, whatever Android allows Kestrel.
     */
    fun filesFolder(context: CustomizationContext): String? = when {
        context == CustomizationContext.Owner || benchmark -> ""
        files -> EVALUATION_FILES
        else -> null
    }

    /**
     * [settings] with the mode, agent-free apps, data tools and network access of [context]'s rounds, and with All-files
     * access only where they reach a folder ([filesFolder]); test mode stays as [settings] say (decision 6).
     */
    fun applied(settings: AgentSettings, context: CustomizationContext): AgentSettings = settings.copy(
        safety = mode?.let { settings.safety.copy(mode = MODES.getValue(it)) } ?: settings.safety,
        agentFree = AgentFreeApps(settings.agentFree.added + agentFreeAdded, settings.agentFree.removed - agentFreeAdded.toSet()),
        dataTools = dataTools ?: settings.dataTools,
        network = network ?: settings.network,
        allFiles = settings.allFiles && filesFolder(context) != null,
    )

    override fun toString(): String =
        "RoundOverrides(mode=$mode, agentFreeAdded=${agentFreeAdded.size}, benchmark=$benchmark, screenshots=$screenshots, testMode=$testMode, dataTools=$dataTools, network=$network, files=$files)"

    companion object {
        /** The evaluation's own folder, which each of its file runs makes and removes. */
        const val EVALUATION_FILES = "Download/KestrelEvaluation"

        val NONE = RoundOverrides()
        val MODES = mapOf("standard" to Mode.STANDARD, "relaxed" to Mode.RELAXED, "full-auto" to Mode.FULL_AUTO)

        /** [mode]'s fixed word in [MODES]. */
        fun word(mode: Mode): String = MODES.entries.first { it.value == mode }.key
    }
}

/** Which apps a session's screenshots may show without asking (plan 9B, decision 2): those that the owner approved, or every app. */
@Serializable
internal enum class ScreenshotScope {
    @SerialName("asked")
    ASKED,

    @SerialName("all")
    ALL_APPS,
}

/** Whether a session keeps the owner's test mode, or lifts its recipient rule on a verified kestrel-aw (plan 9B, decision 6). */
@Serializable
internal enum class TestModeOverride {
    @SerialName("keep")
    KEEP,

    @SerialName("off")
    OFF,
}

/**
 * The owner's switch "Suggest memories, instructions and skills" (spec 22.8 and 22.3.2; D49; plan 8H, "Changes to the
 * design" 17), his setting [SettingKeys.LEARNING_SUGGESTIONS] in [settings]: his rounds read it at each start, and the
 * Review tab shows and changes it.
 */
internal class LearningSwitch(private val settings: SettingsStore) {
    val routes = LearnedRoutes(settings)
    suspend fun on(): Boolean = settings.get(SettingKeys.LEARNING_SUGGESTIONS)

    suspend fun set(on: Boolean) = settings.set(SettingKeys.LEARNING_SUGGESTIONS, on)

    override fun toString(): String = "LearningSwitch"
}

/**
 * The storage of one customization context (spec 22.9.1; plans 8C, 8F and 8H): its store, with its routines' writes
 * ([routineWrites]), its folder, inside whose deletion the learning loop removes a due skill folder ([folder]; plan 8H),
 * the contacts that its tasks found and its screenshot approvals, which are no customizations, its learning switch, and
 * what it changes of the owner's safety settings for its rounds. The owner's space holds the owner's; a session's holds its
 * own.
 */
internal class CustomizationSpace(
    val context: CustomizationContext,
    val store: CustomizationStore,
    val contacts: RecentContacts,
    val screenshots: ScreenshotConsent,
    val folder: CustomizationsFolder,
    /**
     * The space's learning switch, read at each round's start (plan 8H): the owner's "Suggest memories, instructions and
     * skills" ([LearningSwitch]) for his space; an evaluation session's debug-only switch (plan 8E), set only by a debug
     * build's `EvaluationSessions` for a session opened with it, for a session's.
     */
    private val learningSwitch: suspend () -> Boolean,
    private val routes: LearnedRoutes? = null,
    val clockPolicy: dev.kestrel.agent.port.EvaluationClockPolicy? = null,
    val overrides: suspend () -> RoundOverrides,
) {
    suspend fun automaticRoutes(): LearnedRoutes? {
        val mode = if (context == CustomizationContext.Owner) routes?.mode() else overrides().routeLearning
        return routes.takeIf { mode == RouteLearning.AUTO }
    }

    /** A debug script has the lifetime and identity of the space for which it was installed. */
    @Volatile
    internal var scriptedModel: ModelPort? = null

    /**
     * How far the learning loop runs in this space's round that starts now (spec 22.8 and 22.8.3; plans 8E and 8H), the one
     * rule of who learns: fully while its switch is on; with it off, the owner's only counts, and a session's not at all.
     */
    suspend fun scope(): LearningScope = when {
        learningSwitch() -> LearningScope.FULL
        context == CustomizationContext.Owner -> LearningScope.COUNTS
        else -> LearningScope.OFF
    }

    /** The routines of this context, which `save that as` writes (spec 22.6.4; plan 8F). */
    val routineWrites: RoutineWrites get() = store.skills.routineWrites

    init {
        require(store.context == context) { "A space's store is of its own context" }
    }

    override fun toString(): String = "CustomizationSpace(${context::class.simpleName})"
}

/** The evaluation sessions' spaces, which a debug build installs (Task 12): null for a session that is not open. */
internal fun interface EvaluationSpaces {
    suspend fun open(session: String): CustomizationSpace?
}

/**
 * Which customizations a round reads, and the one place that resolves a round's space and makes its pin (spec 22.5.2 and
 * 22.9.1; plan 8C). A later round of a command reads its pin's context and revisions. A command's first round reads the
 * context that its input names ([OPTION], set only by a debug build's hooks) or else the owner's, and pins the approved
 * revisions of that store as the last step of its preparation ([goal]), once nothing can refuse it any more, so that a
 * round that is refused, fails or is cancelled leaves no open pin that no command will end. "Save that as" reads no
 * customizations, and writes only the routines of the saved goal's context ([routine]). A session that is not open refuses
 * the round with [ConversationTexts.SESSION_ENDED]: nothing of it ever falls back to the owner's store. A command's end
 * prunes the store of its pin's context in [scope] and then runs the learning loop's upkeep there ([LearningUpkeep]; plan
 * 8H), and [report] names a failure by its class.
 */
internal class RoundCustomizations(
    val owner: CustomizationSpace,
    private val scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit,
) {
    /** The evaluation sessions' spaces: null in a release build, whose rounds read only the owner's. */
    @Volatile
    internal var evaluations: EvaluationSpaces? = null

    // The commands' ends ([ended]) whose work in [scope] has not ended yet.
    private val endings = AtomicInteger()

    /** What a goal round's own preparation in its space gives: the round refused, or a round that waits only for its pin. */
    sealed interface Preparation {
        class Refused(val setup: RoundSetup.Refused) : Preparation {
            override fun toString(): String = "Refused(${setup.end})"
        }

        /**
         * A round that will run once it has its pin: [ready] makes its setup with the pin and the guidance that reads it,
         * and [release] lets go of what the preparation started (the touch watcher) when no pin can be made.
         */
        class Pending(val release: suspend () -> Unit, val ready: (pin: GuidancePin, guidance: GuidancePort) -> RoundSetup.Ready) : Preparation {
            override fun toString(): String = "Pending"
        }
    }

    /**
     * Prepares a goal's round in the space of its context: [pin] is its record's for a later round, and null for a
     * command's first round. [prepare] is the round's own preparation in that space, which may refuse the round, fail or
     * be cancelled; only once it gave a [Preparation.Pending] round does a first round pin the space's approved revisions.
     * When that pin cannot be made, or the round cannot be made ready with it, the pending round is released and a pin
     * that was made ends before the failure goes on.
     */
    suspend fun goal(pin: GuidancePin?, options: Map<String, String>, prepare: suspend (CustomizationSpace) -> Preparation): RoundSetup {
        val space = (pin?.context ?: contextOf(options))?.let { space(it) } ?: return SESSION_ENDED
        val pending = when (val prepared = prepare(space)) {
            is Preparation.Refused -> return prepared.setup
            is Preparation.Pending -> prepared
        }
        var made: GuidancePin? = null
        try {
            val roundPin = pin ?: firstPin(space).also { made = it }
            // The pin's write is never cancelled half-way, so a cancellation that came during it ends the round here.
            currentCoroutineContext().ensureActive()
            return pending.ready(roundPin, StoreGuidance(space.store, roundPin, space.scope(), space.automaticRoutes()))
        } catch (e: Throwable) {
            made?.let(::ended)
            withContext(NonCancellable) { pending.release() }
            throw e
        }
    }

    /** "Save that as": both its model and its routine writes belong to the saved goal's space. */
    suspend fun routine(context: CustomizationContext, prepare: suspend (CustomizationSpace) -> RoundSetup): RoundSetup =
        space(context)?.let { prepare(it) } ?: SESSION_ENDED

    /**
     * The context that a round of [guidance] runs in, without a pin or a read: its pin's, the saved goal's for "save that
     * as", or for a command's first round the one that [options] name; null when that is a session that is not open, or
     * no context, which refuses the round with [SESSION_ENDED], as [goal] and [routine] refuse it. The debug build's
     * stand-in round, which reads no customizations, takes its context by this rule.
     */
    suspend fun openContext(guidance: RoundGuidance, options: Map<String, String>): CustomizationContext? {
        val context = when (guidance) {
            RoundGuidance.PinFirst -> contextOf(options)
            is RoundGuidance.Pinned -> guidance.pin.context
            is RoundGuidance.Routine -> guidance.context
        }
        return context?.takeIf { space(it) != null }
    }

    /**
     * The memory's writes of the context that [options] name, for Kestrel's own "remember" and "forget" (spec 22.5.5 and
     * 22.9.1; plan 8E); null for a session that is not open.
     */
    suspend fun memoryWrites(options: Map<String, String>): MemoryWrites? = contextOf(options)?.let { space(it) }?.let { MemoryWriter(it.store) }

    /** The space of [context]; null for a session that is not open. */
    suspend fun space(context: CustomizationContext): CustomizationSpace? = when (context) {
        CustomizationContext.Owner -> owner
        is CustomizationContext.Evaluation -> evaluations?.open(context.session)
    }

    /**
     * The command of [pin] ended: in [scope], the store of its pin's context lets go of what the pin held, and then the
     * learning loop's upkeep removes the skill folders that expiry marked ([LearningUpkeep]; plan 8H), outside the run.
     * Each step's failure is reported by its class, and the next step and the next round still run. [ending] counts the end
     * from this call until its work has ended, also when the scope cancels it.
     */
    fun ended(pin: GuidancePin) {
        endings.incrementAndGet()
        scope.launch {
            val space = reporting("The end of a command's customizations") { space(pin.context) } ?: return@launch
            reporting("The end of a command's customizations") { space.store.commandEnded(pin) }
            reporting("The learning loop's upkeep") { LearningUpkeep(space).run() }
        }.invokeOnCompletion { endings.decrementAndGet() }
    }

    /**
     * Whether the end of a command ([ended]) still runs, which writes its context's store after the command's goal has
     * ended, so that the device tests' guard of the owner's store waits for it (gate 8H-2). Any thread.
     */
    val ending: Boolean get() = endings.get() > 0

    // [block]'s result, or null when it failed, which [report] names with [what].
    private suspend fun <T> reporting(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report(what, e)
        null
    }

    // A command's first pin. The store's write is not cancelled half-way, and a pin that the round can no longer get,
    // because it was cancelled meanwhile, ends at once.
    private suspend fun firstPin(space: CustomizationSpace): GuidancePin {
        var made: GuidancePin? = null
        try {
            return withContext(NonCancellable) { space.store.pin().also { made = it } }
        } catch (e: CancellationException) {
            made?.let(::ended)
            throw e
        }
    }

    override fun toString(): String = "RoundCustomizations(evaluations=${evaluations != null})"

    companion object {
        /** The round's option that names an evaluation session (spec 22.9.1), which only the debug hooks set. */
        const val OPTION = "customizations"

        /** A round whose session is not open, or that names no context, is refused with this. */
        val SESSION_ENDED = RoundSetup.Refused(ConversationTexts.SESSION_ENDED, EndReason.KESTREL_ERROR)

        /**
         * The context that a command's [options] name: the owner's without [OPTION], else the session's; null for a value
         * that is no session's id, which names no context, so that the round is refused.
         */
        fun contextOf(options: Map<String, String>): CustomizationContext? = when (val session = options[OPTION]) {
            null -> CustomizationContext.Owner
            else -> if (CustomizationContext.SESSION.matches(session)) CustomizationContext.Evaluation(session) else null
        }
    }
}
