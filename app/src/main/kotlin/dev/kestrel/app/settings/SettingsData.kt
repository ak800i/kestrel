package dev.kestrel.app.settings

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Process
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.app.AppGraph
import dev.kestrel.app.R
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.commands.CommandOptions
import dev.kestrel.app.download.DownloadChoice
import dev.kestrel.app.download.DownloadState
import dev.kestrel.app.download.ModelDownloadSetting
import dev.kestrel.app.download.VoiceSuggestion
import dev.kestrel.app.download.readHardware
import dev.kestrel.app.listen.HearingNow
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.app.listen.NameKnowledge
import dev.kestrel.app.listen.NameTeaching
import dev.kestrel.app.listen.SoundComparing
import dev.kestrel.app.listen.VoiceOptionsSetting
import dev.kestrel.app.listen.storeVoice
import dev.kestrel.app.update.UpdatesView
import dev.kestrel.conversation.engine.AllPastDeletion
import dev.kestrel.conversation.engine.HistoryDeletion
import dev.kestrel.conversation.engine.PastDeletion
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.LogEntry
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.safety.AgentFreeChanges
import dev.kestrel.safety.SafetySettings
import dev.kestrel.voice.VoiceChoice
import dev.kestrel.voice.speak.Spoke
import dev.kestrel.voice.speak.VoicePlayer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What the settings pages read and change. [StoredSettingsData] connects them to Kestrel's stores; tests use a fake. A
 * change that a page stores is made also when the owner leaves the page at once.
 */
interface SettingsData {
    val testMode: Flow<Boolean>

    suspend fun setTestMode(on: Boolean)

    /** The owner's voice and speed (design spec, section 15). */
    val voiceOptions: Flow<VoiceOptionsSetting>

    suspend fun setVoiceOptions(options: VoiceOptionsSetting)

    /** Whether Kestrel still speaks with the voice from before a change, because a call, a task or a reply needs its session. */
    val voicePending: Flow<Boolean> get() = flowOf(false)

    /**
     * Speaks a fixed sentence with [options], and returns when it has been spoken. Throws when the voice fails or Android
     * refuses Kestrel the audio, for example during a call.
     */
    suspend fun tryVoice(options: VoiceOptionsSetting)

    /** The lessons of the page "Teach Kestrel your voice" (sections 8.3 and 15), or null for a fake without them. */
    val nameTeaching: NameTeaching? get() = null

    /** Whether the owner taught Kestrel his voice with the present speech models, for the checklist. */
    val nameTaught: Flow<Boolean> get() = nameTeaching?.names?.map { it.taught is NameKnowledge.Learned } ?: flowOf(false)

    /** Whether the owner chose Kokoro and Piper spoke instead the last time that Kestrel turned on (section 14). */
    val kokoroFailed: Flow<Boolean>

    /**
     * Kokoro's real-time factor on this phone when Kestrel measured it above 1, so that Piper speaks instead, or null
     * (sections 5.3 and 8.2).
     */
    val kokoroSlow: Flow<Float?>

    /** The owner's choices for listening (design spec, section 15). */
    val listening: Flow<ListeningOptions>

    suspend fun setListening(options: ListeningOptions)

    /** How Kestrel hears the owner over the phone's own sound right now (design spec, section 8.11). */
    val hearingNow: Flow<HearingNow> get() = flowOf(HearingNow())

    /** Whether Kestrel is on, without which Android gives it no sound of other apps. */
    val kestrelOn: Flow<Boolean> get() = flowOf(false)

    /** Whether the owner lets Kestrel take the phone's own sound now. */
    val soundAllowed: Flow<Boolean> get() = flowOf(false)

    /** The comparison of the ways to hear the owner over the phone's sound, or null for a fake without it. */
    val soundComparison: SoundComparing? get() = null

    /** The options of the instant commands (design spec, sections 9.5, 9.8 and 15). */
    val commandOptions: Flow<CommandOptions>

    suspend fun setCommandOptions(options: CommandOptions)

    /** The newest [limit] entries of the activity log, newest first. */
    suspend fun activityLog(limit: Int): List<LogEntry<ActivityEvent>>

    /** The newest [limit] entries of the network log, newest first. */
    suspend fun networkLog(limit: Int): List<LogEntry<NetworkEvent>>

    /**
     * The owner's request of each task of [tasks], by the task's ID, given with the time of one of its network requests; a
     * task whose request the activity log does not hold is left out.
     */
    suspend fun taskRequests(tasks: Map<String, Long>): Map<String, String> = emptyMap()

    /** How the open task stands now, or null without one, so that the log's newest task is not taken for one that was cut off. */
    val openTask: GoalPhase? get() = null

    /** The conversation in which the task that began at [startedAt] was asked for, or null when it is not kept any more. */
    suspend fun conversationAt(startedAt: Long): ConversationId? = null

    /** Changes with each write or deletion of the logs, so that a log page reads them again (design D14 of sub-project 6). */
    val logChanges: Flow<Long>

    /**
     * Deletes the history after the page's own question (design spec, section 13.5; design 9.7 of sub-project 7): both
     * logs, every past conversation with the archive's key, the open conversation and the names of the contacts that recent
     * tasks found (plan 8F), through the conversation, which leaves everything alone while a goal is open or one of
     * Kestrel's own requests runs.
     */
    suspend fun deleteHistory(): HistoryDeletion

    /** Kestrel's version name and code, such as "0.1.0 (1)". */
    val version: String

    suspend fun licenceText(licence: Licence): String

    /** Whether the default provider profile can be used, for the checklist's step (design D18 of sub-project 4). */
    val providerReady: Flow<Boolean> get() = flowOf(false)

    /** What the page "Providers and profiles" reads and changes, or null for a fake without providers. */
    val providers: ProviderData? get() = null

    // release plan: the model download

    /** The voice and the network for the download of the models, which step 2 of the checklist shows. */
    val downloadChoice: Flow<DownloadChoice> get() = flowOf(DownloadChoice(VoiceChoice.PIPER, VoiceChoice.PIPER, mobileData = false))

    /** Stores [choice] for the next download. */
    suspend fun setDownloadChoice(choice: DownloadChoice) {}

    /** Where the download of the models stands. */
    val modelDownload: Flow<DownloadState> get() = flowOf(DownloadState.Idle)

    /** Starts a download of the models with [choice], unless one has not ended yet, and stores [choice]. */
    suspend fun downloadModels(choice: DownloadChoice) {}

    /** Stops the download of the models; its part files stay for the next one. */
    fun cancelModelDownload() {}

    // sub-project 5B: safety

    /** The safety settings: test mode, the mode and test mode's names (design D13, D18 and D26 of sub-project 5). */
    val safety: Flow<SafetySettings> get() = flowOf(SafetySettings())

    /** Stores the safety settings that [change] makes of the stored ones. */
    suspend fun setSafety(change: (SafetySettings) -> SafetySettings) {}

    /** The owner's changes to the shipped list of agent-free apps (design D16 of sub-project 5). */
    val agentFree: Flow<AgentFreeChanges> get() = flowOf(AgentFreeChanges())

    /** Stores the agent-free changes that [change] makes of the stored ones, under the store's lock (as [setSafety]). */
    suspend fun setAgentFree(change: (AgentFreeChanges) -> AgentFreeChanges) {}

    /** The launcher apps of the owner's profile, for "Add an app" and the suggestions (design D16). */
    suspend fun launcherApps(): List<LauncherApp> = emptyList()

    /** Notes that the owner has reviewed the suggested agent-free apps, which completes the checklist's step (design D26). */
    suspend fun setAgentFreeReviewed() {}

    /** Whether the owner has reviewed the suggested agent-free apps once, for the checklist (design D26 of sub-project 5). */
    val agentFreeReviewed: Flow<Boolean> get() = flowOf(false)

    /** Whether the owner has chosen Kestrel's folder, for the checklist (spec 22.4.1; plan 8D). */
    val folderChosen: Flow<Boolean> get() = flowOf(false)

    // sub-project 5C: screenshot approvals

    /** The apps that may send screenshots to a provider without asking (design D20 and D26 of sub-project 5), with names. */
    val screenshotApprovals: Flow<List<dev.kestrel.app.agent.eyes.ScreenshotApprovalRow>> get() = flowOf(emptyList())

    /** Takes back one approval: the screenshot question comes again for that app and provider. */
    suspend fun revokeScreenshots(row: dev.kestrel.app.agent.eyes.ScreenshotApprovalRow) {}

    /** Whether screenshots, recordings and casting may show Kestrel's screens (D35). */
    val allowScreenshots: Flow<Boolean> get() = flowOf(false)

    suspend fun setAllowScreenshots(on: Boolean) {}

    // Sub-project 7: the Conversations page

    /** The Conversations page's settings (design 13 of sub-project 7). */
    val conversations: Flow<ConversationSettings> get() = flowOf(ConversationSettings())

    suspend fun setConversations(settings: ConversationSettings) {}

    /** Whether the default profile counts AI Credits, so that the page offers a round's credits (design 13). */
    val countsCredits: Flow<Boolean> get() = flowOf(false)

    /**
     * "Delete all past conversations" (design 9.5 of sub-project 7): every closed conversation goes; the open one stays. A
     * call while one runs deletes nothing again and gets the running one's outcome.
     */
    suspend fun deleteAllPast(): PastDeletion = PastDeletion.DELETED

    /** "Delete all past conversations" as it stands, which the page shows also after the owner left it (review B-M4). */
    val allPastDeletion: Flow<AllPastDeletion> get() = flowOf(AllPastDeletion.Idle)

    // sub-project 6C: the Advanced page

    /** The Advanced page's settings: the owner's choice for "Mark untrusted text" (design D13 of sub-project 6). */
    val advanced: Flow<AdvancedSettings> get() = flowOf(AdvancedSettings())

    /** Stores the Advanced settings that [change] makes of the stored ones. */
    suspend fun setAdvanced(change: (AdvancedSettings) -> AdvancedSettings) {}

    // 1.4.0: the page "Network access"

    /** What Kestrel may reach on the network for a task (spec 15, D55). */
    val networkAccess: Flow<NetworkAccess> get() = flowOf(NetworkAccess.RESTRICTED)

    suspend fun setNetworkAccess(access: NetworkAccess) {}

    /** Whether the default profile's provider can search the web (D55). */
    val webSearch: Flow<Boolean> get() = flowOf(false)

    // D57: Kestrel's updates, on the page About Kestrel

    val updates: Flow<UpdatesView> get() = flowOf(UpdatesView())

    suspend fun checkForUpdates() {}

    suspend fun setAutomaticUpdates(on: Boolean) {}

    suspend fun skipUpdate() {}

    /** Starts the update to the offered release, or goes on with it; [mobileData]: also on a network that counts its data. */
    fun startUpdate(mobileData: Boolean) {}

    /** Stops the update's download; what came stays for the next one. */
    fun cancelUpdate() {}
}

/**
 * "Try it" with Kokoro while Kestrel listens with Piper, because Kokoro is too slow on this phone: a second Kokoro beside
 * the session would load several hundred MB, so the page asks the owner to turn Kestrel off first (plan 2E).
 */
class KokoroTooSlowException : IllegalStateException("Kokoro is too slow on this phone while Kestrel listens")

class StoredSettingsData(private val graph: AppGraph, private val context: Context) : SettingsData {
    private val writes = Mutex()

    override val testMode: Flow<Boolean> = graph.settings.observe(SettingKeys.SAFETY).map { it.testMode }

    override suspend fun setTestMode(on: Boolean) = write {
        graph.settings.set(SettingKeys.SAFETY, graph.settings.get(SettingKeys.SAFETY).copy(testMode = on))
    }

    override val voiceOptions: Flow<VoiceOptionsSetting> = graph.settings.observe(SettingKeys.VOICE)

    override suspend fun setVoiceOptions(options: VoiceOptionsSetting) = write {
        graph.settings.storeVoice(options) { graph.voiceRenewal.renew() }
    }

    override val voicePending: Flow<Boolean> get() = graph.voiceRenewal.pending

    // With the voice that the open voice session speaks with, the session speaks the sample, so that no second copy of
    // the voice, several hundred MB for Kokoro, is loaded beside it. Otherwise a voice and a player of its own, which
    // are closed afterwards, and whose memory then goes back to the system (design spec, section 8.5): the voice on the
    // page itself, without the session's fallback to Piper, so that a Kokoro that does not load shows as a failure.
    override suspend fun tryVoice(options: VoiceOptionsSetting) {
        val sample = context.getString(R.string.voice_sample)
        val spoke = graph.listening.speakWithSessionVoice(options.options(), sample) ?: run {
            // Plan 2E: where Kokoro is too slow, the open session speaks with Piper, and a second Kokoro beside it would
            // load several hundred MB. The session's own reason counts, because a tap on Kokoro forgets the stored measure.
            if (options.voice == VoiceChoice.KOKORO && graph.sessionSpeaksPiperForSlowKokoro()) {
                throw KokoroTooSlowException()
            }
            null
        } ?: withContext(Dispatchers.IO) {
            // The memory goes back also after a load that failed, and when the owner left the page.
            graph.engineMemory.releasing {
                graph.voice.synthesizer(options.options()).use { voice ->
                    val player = VoicePlayer(context, voice)
                    try {
                        player.speak(sample).await()
                    } finally {
                        // As VoiceSession.close does: a cancelled caller still waits until the player no longer uses
                        // the voice.
                        withContext(NonCancellable) { player.close() }
                    }
                }
            }
        }
        check(spoke != Spoke.REFUSED) { "Android refused the audio" }
    }

    override val kokoroFailed: Flow<Boolean> = graph.kokoroFailed

    override val nameTeaching: NameTeaching get() = graph.nameTeacher

    override val providerReady: Flow<Boolean> get() = graph.providers.providerReady

    override val providers: ProviderData by lazy { StoredProviderData(graph.providers) }

    // release plan: the stored model download

    // Read once, by the flow below on Dispatchers.IO: the CPU's speed comes from files of the kernel.
    private val suggestedVoice: VoiceChoice by lazy { VoiceSuggestion.of(readHardware(context)) }

    override val downloadChoice: Flow<DownloadChoice> =
        graph.settings.observe(SettingKeys.MODEL_DOWNLOAD)
            .map { DownloadChoice(it.voice ?: suggestedVoice, suggestedVoice, it.mobileData) }
            .flowOn(Dispatchers.IO)

    override suspend fun setDownloadChoice(choice: DownloadChoice) = write {
        graph.settings.set(SettingKeys.MODEL_DOWNLOAD, ModelDownloadSetting(choice.voice, choice.mobileData))
    }

    override val modelDownload: Flow<DownloadState> get() = graph.modelDownloads.state

    // The download starts before the choice is stored, so that leaving the page at once cannot stop it.
    override suspend fun downloadModels(choice: DownloadChoice) {
        graph.modelDownloads.start(kokoro = choice.voice == VoiceChoice.KOKORO, mobileData = choice.mobileData) {
            // The chosen voice counts once its files are on the phone.
            setVoiceOptions(graph.settings.get(SettingKeys.VOICE).copy(voice = choice.voice))
        }
        setDownloadChoice(choice)
    }

    override fun cancelModelDownload() = graph.modelDownloads.cancel()

    // sub-project 5B: stored safety

    override val agentFreeReviewed: Flow<Boolean> = graph.settings.observe(SettingKeys.AGENT_FREE_REVIEWED)

    override val folderChosen: Flow<Boolean> = graph.settings.observe(SettingKeys.CUSTOMIZATION_FOLDER).map { it.record != null }

    override val safety: Flow<SafetySettings> = graph.settings.observe(SettingKeys.SAFETY)

    override suspend fun setSafety(change: (SafetySettings) -> SafetySettings) = write {
        graph.settings.set(SettingKeys.SAFETY, change(graph.settings.get(SettingKeys.SAFETY)))
    }

    override val agentFree: Flow<AgentFreeChanges> = graph.settings.observe(SettingKeys.AGENT_FREE_APPS)

    // From the stored value, so that a second tap before the page shows the first change keeps both (task-5b-16-review M1).
    override suspend fun setAgentFree(change: (AgentFreeChanges) -> AgentFreeChanges) = write {
        graph.settings.set(SettingKeys.AGENT_FREE_APPS, change(graph.settings.get(SettingKeys.AGENT_FREE_APPS)))
    }

    override suspend fun setAgentFreeReviewed() = write { graph.settings.set(SettingKeys.AGENT_FREE_REVIEWED, true) }

    // The owner's own profile only, as open_app sees it (design D11), without Kestrel itself.
    override suspend fun launcherApps(): List<LauncherApp> = withContext(Dispatchers.IO) {
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return@withContext emptyList()
        launcher.getActivityList(null, Process.myUserHandle())
            .map { LauncherApp(it.label.toString(), it.applicationInfo.packageName, null) }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
    }

    // sub-project 5C: stored screenshot approvals

    override val screenshotApprovals: Flow<List<dev.kestrel.app.agent.eyes.ScreenshotApprovalRow>> =
        graph.screenshotApprovals.all.map { approvals -> approvals.map(::approvalRow) }.flowOn(Dispatchers.IO)

    override suspend fun revokeScreenshots(row: dev.kestrel.app.agent.eyes.ScreenshotApprovalRow) =
        write { graph.screenshotApprovals.revoke(row.approval) }

    override val allowScreenshots: Flow<Boolean> = graph.settings.observe(SettingKeys.ALLOW_SCREENSHOTS)

    override suspend fun setAllowScreenshots(on: Boolean) = write { graph.settings.set(SettingKeys.ALLOW_SCREENSHOTS, on) }

    // The app's label and the provider's name from the catalog, each falling back to its ID.
    private fun approvalRow(approval: dev.kestrel.app.agent.eyes.ScreenshotApproval): dev.kestrel.app.agent.eyes.ScreenshotApprovalRow {
        val packages = context.packageManager
        val app = try {
            packages.getApplicationLabel(
                packages.getApplicationInfo(approval.packageName, android.content.pm.PackageManager.ApplicationInfoFlags.of(0)),
            ).toString()
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            approval.packageName
        }
        val provider = graph.catalog.provider(approval.providerId)?.label ?: approval.providerId
        return dev.kestrel.app.agent.eyes.ScreenshotApprovalRow(approval, app, provider)
    }

    // installedAt's first read is a binder call, so the page's collector does not make it on the main thread.
    override val kokoroSlow: Flow<Float?> =
        graph.settings.observe(SettingKeys.KOKORO_SPEED)
            .map { it.tooSlow(graph.voice.kokoroModel, graph.installedAt) }
            .flowOn(Dispatchers.IO)

    override val listening: Flow<ListeningOptions> = graph.settings.observe(SettingKeys.LISTENING_OPTIONS)

    override suspend fun setListening(options: ListeningOptions) = write {
        graph.settings.set(SettingKeys.LISTENING_OPTIONS, options)
    }

    override val hearingNow: Flow<HearingNow> get() = graph.overSound.overMedia.now

    override val kestrelOn: Flow<Boolean> get() = graph.listening.kestrelOn

    override val soundAllowed: Flow<Boolean> get() = graph.overSound.allowed

    override val soundComparison: SoundComparing get() = graph.soundComparison

    override val commandOptions: Flow<CommandOptions> = graph.settings.observe(SettingKeys.COMMANDS)

    override suspend fun setCommandOptions(options: CommandOptions) = write {
        graph.settings.set(SettingKeys.COMMANDS, options)
    }

    // Section 15: each change counts, also when the owner leaves the page at once. The write runs in the graph's scope,
    // which outlives the page, behind one lock for every page, so that the writes keep their order: each one queues at
    // the lock before its caller's first suspension, and a caller's cancellation does not cancel it. A failure goes to
    // the graph's handler, which logs its classes only.
    private suspend fun write(change: suspend () -> Unit) {
        graph.scope.launch(start = CoroutineStart.UNDISPATCHED) { writes.withLock { change() } }.join()
    }

    override suspend fun activityLog(limit: Int) = graph.logs.activity(limit)

    override suspend fun networkLog(limit: Int) = graph.logs.network(limit)

    override suspend fun taskRequests(tasks: Map<String, Long>): Map<String, String> = buildMap {
        for ((task, at) in tasks) {
            val finder = RequestFinder(task)
            graph.logs.activityBack(at, finder::visit)
            finder.request?.let { put(task, it) }
        }
    }

    override val openTask: GoalPhase? get() = graph.conversations.view.value.goal

    override suspend fun conversationAt(startedAt: Long): ConversationId? = graph.pastConversations.at(startedAt)

    override val logChanges: Flow<Long> = graph.logs.changes

    override suspend fun deleteHistory(): HistoryDeletion = graph.conversations.deleteHistory()

    override val conversations: Flow<ConversationSettings> = graph.settings.observe(SettingKeys.CONVERSATIONS)

    override suspend fun setConversations(settings: ConversationSettings) = write {
        graph.settings.set(SettingKeys.CONVERSATIONS, settings)
    }

    // Design 13 of sub-project 7: the round's credits only for a default profile that counts them, by the agent's own rule.
    override val countsCredits: Flow<Boolean> =
        graph.settings.observe(SettingKeys.PROVIDERS).map { it.defaultProfile?.countsCredits == true }

    override suspend fun deleteAllPast(): PastDeletion = graph.conversations.deleteAllPast()

    override val allPastDeletion: Flow<AllPastDeletion> = graph.conversations.allPastDeletion

    // sub-project 6C: the stored Advanced settings

    override val advanced: Flow<AdvancedSettings> = graph.settings.observe(SettingKeys.ADVANCED)

    override suspend fun setAdvanced(change: (AdvancedSettings) -> AdvancedSettings) = write {
        graph.settings.set(SettingKeys.ADVANCED, change(graph.settings.get(SettingKeys.ADVANCED)))
    }

    // 1.4.0: the stored network access

    override val networkAccess: Flow<NetworkAccess> = graph.settings.observe(SettingKeys.NETWORK_ACCESS)

    override suspend fun setNetworkAccess(access: NetworkAccess) = write { graph.settings.set(SettingKeys.NETWORK_ACCESS, access) }

    override val webSearch: Flow<Boolean>
        get() = graph.providers.stored.map { it?.defaultProfile }.distinctUntilChanged().map { graph.appModels.hasWebSearch() }.flowOn(Dispatchers.IO)

    override val updates: Flow<UpdatesView> get() = graph.updates.view

    // In the graph's scope, as the writes, but not behind their lock: a check may wait 30 s for GitHub.
    override suspend fun checkForUpdates() {
        graph.scope.launch { graph.updates.checkNow() }.join()
    }

    override suspend fun setAutomaticUpdates(on: Boolean) = write { graph.updates.setAutomatic(on) }

    override suspend fun skipUpdate() = write { graph.updates.skip() }

    override fun startUpdate(mobileData: Boolean) = graph.updates.start(mobileData)

    override fun cancelUpdate() = graph.updates.cancel()

    override val version: String by lazy {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} (${info.longVersionCode})"
    }

    override suspend fun licenceText(licence: Licence): String = withContext(Dispatchers.IO) {
        context.assets.open(licence.asset).bufferedReader().use { it.readText() }
    }
}
