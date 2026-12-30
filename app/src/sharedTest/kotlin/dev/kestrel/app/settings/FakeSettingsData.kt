package dev.kestrel.app.settings

import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.app.agent.eyes.ScreenshotApprovalRow
import dev.kestrel.app.commands.CommandOptions
import dev.kestrel.app.download.DownloadChoice
import dev.kestrel.app.download.DownloadState
import dev.kestrel.app.listen.HearingNow
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.app.listen.NameTeaching
import dev.kestrel.app.listen.SoundComparing
import dev.kestrel.app.listen.VoiceOptionsSetting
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The settings app's data in the tests, which each test changes; what the pages write is read back from it. */
internal class FakeSettingsData : SettingsData {
    override val testMode = MutableStateFlow(true)
    override val listening = MutableStateFlow(ListeningOptions())
    override val hearingNow = MutableStateFlow(HearingNow())
    override val kestrelOn = MutableStateFlow(false)
    override val soundAllowed = MutableStateFlow(false)
    override var soundComparison: SoundComparing? = null
    override val commandOptions = MutableStateFlow(CommandOptions())
    override val version = "9.9.9 (99)"
    override var providers: ProviderData? = null
    override var nameTeaching: NameTeaching? = null

    override val allowScreenshots = MutableStateFlow(false)

    override suspend fun setAllowScreenshots(on: Boolean) {
        allowScreenshots.value = on
    }

    // sub-project 5B: fake safety
    override val agentFreeReviewed = MutableStateFlow(false)
    override val folderChosen = MutableStateFlow(true)
    override val safety = MutableStateFlow(SafetySettings())
    override val agentFree = MutableStateFlow(AgentFreeChanges())
    var apps = emptyList<LauncherApp>()
    var agentFreeLate = false
    var storedAgentFree = AgentFreeChanges()

    override suspend fun setSafety(change: (SafetySettings) -> SafetySettings) {
        safety.value = change(safety.value)
    }

    override suspend fun setAgentFree(change: (AgentFreeChanges) -> AgentFreeChanges) {
        storedAgentFree = change(storedAgentFree)
        if (!agentFreeLate) agentFree.value = storedAgentFree
    }

    /** Holds the reading of the launcher apps while a test keeps it locked. */
    val appsRead = Mutex()

    override suspend fun launcherApps(): List<LauncherApp> = appsRead.withLock { apps }

    override suspend fun setAgentFreeReviewed() {
        agentFreeReviewed.value = true
    }

    // sub-project 5C: fake screenshot approvals
    val approvals = MutableStateFlow<List<ScreenshotApprovalRow>>(emptyList())

    override val screenshotApprovals: Flow<List<ScreenshotApprovalRow>>
        get() = approvals

    override suspend fun revokeScreenshots(row: ScreenshotApprovalRow) {
        approvals.value = approvals.value - row
    }

    // sub-project 6C: the fake Advanced settings
    override val advanced = MutableStateFlow(AdvancedSettings())

    override suspend fun setAdvanced(change: (AdvancedSettings) -> AdvancedSettings) {
        advanced.value = change(advanced.value)
    }

    // Sub-project 7: the fake Conversations page
    override val conversations = MutableStateFlow(ConversationSettings())
    val credits = MutableStateFlow(false)
    var pastDeletions = 0

    override val countsCredits: Flow<Boolean> get() = credits

    override suspend fun setConversations(settings: ConversationSettings) {
        conversations.value = settings
    }

    override val allPastDeletion = MutableStateFlow<AllPastDeletion>(AllPastDeletion.Idle)

    override suspend fun deleteAllPast(): PastDeletion {
        pastDeletions++
        allPastDeletion.value = AllPastDeletion.Ended(PastDeletion.DELETED)
        return PastDeletion.DELETED
    }

    // release plan: the fake model download
    val choice = MutableStateFlow(DownloadChoice(VoiceChoice.PIPER, VoiceChoice.PIPER, mobileData = false))
    val download = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloads = mutableListOf<DownloadChoice>()
    var cancels = 0

    override val downloadChoice: Flow<DownloadChoice> get() = choice

    override suspend fun setDownloadChoice(choice: DownloadChoice) {
        this.choice.value = choice
    }

    override val modelDownload: Flow<DownloadState> get() = download

    override suspend fun downloadModels(choice: DownloadChoice) {
        downloads += choice
    }

    override fun cancelModelDownload() {
        cancels++
    }

    // D57: the fake updates
    override val updates = MutableStateFlow(UpdatesView())
    val updateCalls = mutableListOf<String>()

    override suspend fun checkForUpdates() {
        updateCalls += "check"
    }

    override suspend fun setAutomaticUpdates(on: Boolean) {
        updateCalls += "automatic $on"
    }

    override suspend fun skipUpdate() {
        updateCalls += "skip"
    }

    override fun startUpdate(mobileData: Boolean) {
        updateCalls += "update $mobileData"
    }

    override fun cancelUpdate() {
        updateCalls += "cancel"
    }

    var activity = emptyList<LogEntry<ActivityEvent>>()
    var network = emptyList<LogEntry<NetworkEvent>>()
    var deletions = 0
    var deletion = HistoryDeletion.DELETED
    val opened = mutableListOf<Licence>()

    override suspend fun licenceText(licence: Licence): String {
        opened += licence
        return "The first paragraph,\nwrapped.\n\nThe second paragraph."
    }

    override suspend fun setTestMode(on: Boolean) {
        testMode.value = on
    }

    override val voiceOptions = MutableStateFlow(VoiceOptionsSetting())
    val tried = mutableListOf<VoiceOptionsSetting>()

    override suspend fun setVoiceOptions(options: VoiceOptionsSetting) {
        voiceOptions.value = options
    }

    var tryFailure: Exception? = null

    override suspend fun tryVoice(options: VoiceOptionsSetting) {
        tried += options
        tryFailure?.let { throw it }
    }

    override val voicePending = MutableStateFlow(false)
    override val kokoroFailed = MutableStateFlow(false)
    override val kokoroSlow = MutableStateFlow<Float?>(null)

    override suspend fun setListening(options: ListeningOptions) {
        listening.value = options
    }

    override suspend fun setCommandOptions(options: CommandOptions) {
        commandOptions.value = options
    }

    override suspend fun activityLog(limit: Int) = activity.take(limit)

    override suspend fun networkLog(limit: Int) = network.take(limit)

    override suspend fun taskRequests(tasks: Map<String, Long>): Map<String, String> = tasks.mapNotNull { (task, at) ->
        val finder = RequestFinder(task)
        activity.filter { it.timestampMillis <= at }.all(finder::visit)
        finder.request?.let { task to it }
    }.toMap()

    override var openTask: GoalPhase? = null
    var conversation: ConversationId? = null

    override suspend fun conversationAt(startedAt: Long): ConversationId? = conversation

    override val logChanges = MutableStateFlow(0L)

    override suspend fun deleteHistory(): HistoryDeletion {
        deletions++
        if (deletion == HistoryDeletion.DELETED) {
            activity = emptyList()
            network = emptyList()
            logChanges.value++
        }
        return deletion
    }
}
