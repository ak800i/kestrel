package dev.kestrel.app

import android.Manifest
import android.app.AlarmManager
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.UseRecordings
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.port.EyesPort
import dev.kestrel.agent.port.NoEyes
import dev.kestrel.app.agent.AppGoalEnvironment
import dev.kestrel.app.agent.AppModels
import dev.kestrel.app.agent.CacheState
import dev.kestrel.app.agent.CallBackstop
import dev.kestrel.app.agent.LogTaskLog
import dev.kestrel.app.agent.PermissionActivity
import dev.kestrel.app.agent.Permissions
import dev.kestrel.app.agent.RoundFiles
import dev.kestrel.app.agent.RoundModels
import dev.kestrel.app.agent.SharedFileProvider
import dev.kestrel.app.agent.WebAccess
import dev.kestrel.app.assist.KestrelAssistantService
import dev.kestrel.app.commands.CommandEnvironment
import dev.kestrel.app.commands.CommandOptions
import dev.kestrel.app.commands.CommandRunner
import dev.kestrel.app.commands.InstantCommands
import dev.kestrel.app.commands.LauncherCatalog
import dev.kestrel.app.commands.ScreenTargets
import dev.kestrel.app.conversation.AndroidConversationClock
import dev.kestrel.app.conversation.AndroidOwnerSupport
import dev.kestrel.app.conversation.AndroidPhoneSound
import dev.kestrel.app.conversation.AndroidWakeAlarm
import dev.kestrel.app.conversation.AppOffVoice
import dev.kestrel.app.conversation.CardDesk
import dev.kestrel.app.conversation.CardOffers
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.conversation.ConversationSignals
import dev.kestrel.app.conversation.GoalBar
import dev.kestrel.app.conversation.LoadedVoice
import dev.kestrel.app.conversation.OwnerHistory
import dev.kestrel.app.conversation.PermissionDialog
import dev.kestrel.app.conversation.ReplyScreen
import dev.kestrel.app.conversation.RoomTranscriptArchive
import dev.kestrel.app.conversation.TalkBack
import dev.kestrel.app.conversation.TextChannel
import dev.kestrel.app.conversation.TypedConversation
import dev.kestrel.app.conversation.VoiceChannel
import dev.kestrel.app.conversation.playerVoices
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.conversation.screen.PastConversations
import dev.kestrel.app.conversation.screen.StartableStore
import dev.kestrel.app.conversation.storedConversationSettings
import dev.kestrel.app.customization.ArchiveSettings
import dev.kestrel.app.customization.ConversionStart
import dev.kestrel.app.customization.CustomizationSpace
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.RecentContactsStore
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.customization.RoundCustomizations
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.SettingsTransaction
import dev.kestrel.app.customization.SkillDrafting
import dev.kestrel.app.customization.folder.ContextFolder
import dev.kestrel.app.customization.folder.FolderPass
import dev.kestrel.app.customization.folder.FolderScheduler
import dev.kestrel.app.customization.folder.SafFolder
import dev.kestrel.app.customization.folder.SafGrants
import dev.kestrel.app.customization.folder.SafTreeRelations
import dev.kestrel.app.customization.folder.SettingsFolderStore
import dev.kestrel.app.customization.screen.CustomizationNote
import dev.kestrel.app.customization.screen.CustomizationsLog
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.app.download.ModelDownloadSetting
import dev.kestrel.app.download.ModelDownloads
import dev.kestrel.app.download.downloadBlockedBy
import dev.kestrel.app.download.gatewayDownloader
import dev.kestrel.app.download.networkKind
import dev.kestrel.app.goal.ButtonActs
import dev.kestrel.app.goal.GoalForeground
import dev.kestrel.app.goal.GoalNotification
import dev.kestrel.app.goal.GoalService
import dev.kestrel.app.goal.OutcomeBoard
import dev.kestrel.app.listen.AndroidCallApi
import dev.kestrel.app.listen.AndroidCallMonitor
import dev.kestrel.app.listen.AndroidCallScreen
import dev.kestrel.app.listen.AndroidExitRecords
import dev.kestrel.app.listen.AndroidListeningConditions
import dev.kestrel.app.listen.BoostWordBudget
import dev.kestrel.app.listen.BoostWordSource
import dev.kestrel.app.listen.CallActions
import dev.kestrel.app.listen.CalledNames
import dev.kestrel.app.listen.EngineMemory
import dev.kestrel.app.listen.FeedbackBar
import dev.kestrel.app.listen.HearingOverSound
import dev.kestrel.app.listen.KokoroSpeed
import dev.kestrel.app.listen.LauncherAppLabels
import dev.kestrel.app.listen.LearnedName
import dev.kestrel.app.listen.Listening
import dev.kestrel.app.listen.ListeningAfterUpdate
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.app.listen.ListeningService
import dev.kestrel.app.listen.ListeningSetting
import dev.kestrel.app.listen.ModeMemory
import dev.kestrel.app.listen.NameCheck
import dev.kestrel.app.listen.NameEngines
import dev.kestrel.app.listen.NamePhase
import dev.kestrel.app.listen.NameStore
import dev.kestrel.app.listen.NameTeacher
import dev.kestrel.app.listen.NameTeaching
import dev.kestrel.app.listen.OtherAudioWatch
import dev.kestrel.app.listen.OwnName
import dev.kestrel.app.listen.OwnedBar
import dev.kestrel.app.listen.PhoneStateGrant
import dev.kestrel.app.listen.PlaybackConsent
import dev.kestrel.app.listen.PreviousExit
import dev.kestrel.app.listen.ProblemNotifications
import dev.kestrel.app.listen.ScreenBoostWords
import dev.kestrel.app.listen.ScreenTurns
import dev.kestrel.app.listen.Session
import dev.kestrel.app.listen.SessionListener
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.listen.SessionRenewal
import dev.kestrel.app.listen.SettingsOpener
import dev.kestrel.app.listen.SoundComparing
import dev.kestrel.app.listen.SoundComparison
import dev.kestrel.app.listen.SoundOfferNotification
import dev.kestrel.app.listen.SpeakerMedia
import dev.kestrel.app.listen.StopReason
import dev.kestrel.app.listen.StoredMode
import dev.kestrel.app.listen.Timeline
import dev.kestrel.app.listen.UnboundServiceCheck
import dev.kestrel.app.listen.VoiceOptionsSetting
import dev.kestrel.app.listen.VoiceSession
import dev.kestrel.app.listen.VoiceSessions
import dev.kestrel.app.listen.current
import dev.kestrel.app.listen.loadStoredVoice
import dev.kestrel.app.listen.measuredTooSlow
import dev.kestrel.app.listen.realTimeFactor
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.orchestrator.Mode
import dev.kestrel.app.orchestrator.forVoice
import dev.kestrel.app.phone.AndroidClockChanges
import dev.kestrel.app.phone.AndroidScreenSource
import dev.kestrel.app.phone.PhoneSignals
import dev.kestrel.app.providers.BundledCatalog
import dev.kestrel.app.providers.ProviderAllowlist
import dev.kestrel.app.providers.StoredCredentials
import dev.kestrel.app.settings.AdvancedSettings
import dev.kestrel.app.update.AndroidUpdatePhone
import dev.kestrel.app.update.StoredUpdates
import dev.kestrel.app.update.UpdateNotification
import dev.kestrel.app.update.UpdateSetting
import dev.kestrel.app.update.Updates
import dev.kestrel.app.update.gatewayReleases
import dev.kestrel.app.update.gatewayUpdateDownloader
import dev.kestrel.commands.CommandVocabulary
import dev.kestrel.conversation.engine.AllPastDeletion
import dev.kestrel.conversation.engine.ConversationEngine
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.engine.PastDeletion
import dev.kestrel.conversation.engine.TimerSource
import dev.kestrel.conversation.goal.GoalRunner
import dev.kestrel.conversation.goal.PendingInputs
import dev.kestrel.conversation.local.LocalRequests
import dev.kestrel.conversation.machine.ConversationEvent
import dev.kestrel.conversation.machine.ConversationState
import dev.kestrel.conversation.machine.MachineStep
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.conversation.store.ArchiveNote
import dev.kestrel.conversation.store.ArchivedConversationStore
import dev.kestrel.conversation.store.HistorySearch
import dev.kestrel.conversation.store.Retention
import dev.kestrel.conversation.transcript.TranscriptStore
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.folder.ExternalStorageIds
import dev.kestrel.customization.folder.FolderChoice
import dev.kestrel.customization.folder.FolderOwnership
import dev.kestrel.customization.folder.FolderSync
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.learning.LearningGroupSteps
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Ids
import dev.kestrel.datatools.files.FileAccess
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.describeWithoutMessagesByCause
import dev.kestrel.privacy.network.BlockedRequestException
import dev.kestrel.privacy.network.LogPathTag
import dev.kestrel.privacy.network.NetworkClock
import dev.kestrel.privacy.network.NetworkGateway
import dev.kestrel.privacy.network.NetworkLogWriter
import dev.kestrel.privacy.network.NetworkPolicy
import dev.kestrel.privacy.network.TaskTag
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.web.PageRenderer
import dev.kestrel.privacy.web.WebClient
import dev.kestrel.providers.catalog.Catalog
import dev.kestrel.providers.chat.CacheFields
import dev.kestrel.providers.cost.Spending
import dev.kestrel.providers.credentials.CredentialVault
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderHttp
import dev.kestrel.providers.profiles.ProvidersSetting
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.AgentFreeChanges
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.ScreenSession
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.act.TouchSource
import dev.kestrel.voice.NativeMemory
import dev.kestrel.voice.Synthesizer
import dev.kestrel.voice.VoiceEngines
import dev.kestrel.voice.VoiceOptions
import dev.kestrel.voice.listen.MicCapture
import dev.kestrel.voice.listen.Microphone
import dev.kestrel.voice.models.DownloadProgress
import dev.kestrel.voice.models.Engine
import dev.kestrel.voice.models.ModelFiles
import dev.kestrel.voice.models.ModelManifest
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.Call
import java.io.File
import java.security.SecureRandom

/** Every setting that Kestrel stores. */
object SettingKeys {
    val SAFETY = SettingKey("safety", SafetySettings.serializer(), SafetySettings())

    /** The owner's voice and speed (design spec, sections 8.2 and 15). */
    val VOICE = SettingKey("voice", VoiceOptionsSetting.serializer(), VoiceOptionsSetting())

    /** How the owner says "Kestrel", as the page "Teach Kestrel your voice" learned it (design spec, section 8.3). */
    val LEARNED_NAME = SettingKey("learned-name", LearnedName.serializer(), LearnedName())

    /** The name that the owner gave Kestrel beside "Kestrel", and how he says it (design spec, section 8.3). */
    val OWN_NAME = SettingKey("own-name", OwnName.serializer(), OwnName())

    /** Kokoro's speed on this phone, measured at its first load for each model and install (sections 5.3 and 8.2). */
    val KOKORO_SPEED = SettingKey("kokoro-speed", KokoroSpeed.serializer(), KokoroSpeed())

    /** The listening mode that Kestrel turns on in again after its process restarts (design spec, sections 8.5 and 14.4). */
    val LISTENING = SettingKey("listening", ListeningSetting.serializer(), ListeningSetting())

    /** The owner's choices for listening (design spec, sections 8.5, 8.7, 8.8 and 15). */
    val LISTENING_OPTIONS = SettingKey("listening-options", ListeningOptions.serializer(), ListeningOptions())

    /** The options of the instant commands: "Require verbs" and where the numbers go (design spec, sections 9.8 and 15). */
    val COMMANDS = SettingKey("commands", CommandOptions.serializer(), CommandOptions())

    /**
     * The provider profiles, the default profile, the switches of the borrowed sign-ins and the ChatGPT plan's registration
     * (design spec, section 10.6). Credentials are not in it.
     */
    val PROVIDERS = SettingKey("providers", ProvidersSetting.serializer(), ProvidersSetting())

    /** Each profile's credits and tokens of this month and the one before (design spec, section 10.6). */
    val SPENDING = SettingKey("spending", Spending.serializer(), Spending())

    // sub-project 5B: keys

    /** Whether the owner has reviewed the suggested agent-free apps once, the checklist's step (design D26 of sub-project 5). */
    val AGENT_FREE_REVIEWED = SettingKey("agent-free-reviewed", Boolean.serializer(), false)

    /**
     * The touch watcher's branch on this device (design D19 of sub-project 5), which the debug hook agent-touch-source
     * stores from the owner's sitting's result; each new screen session takes it. Its stored name is from when it also held
     * a rule per device.
     */
    val TOUCH_SOURCE = SettingKey("touch-rule", TouchSource.serializer(), TouchSource())

    /**
     * Whether a live sitting is open (design D28 of sub-project 5): a debug build's task with the hook's extra `live` runs
     * against the real profile only while it is true. Only plan 5C's hook `agent-live` changes it.
     */
    val AGENT_LIVE_SESSION = SettingKey("agent-live-session", Boolean.serializer(), false)

    /** The owner's changes to the shipped list of agent-free apps (design D16 of sub-project 5; review B M6). */
    val AGENT_FREE_APPS = SettingKey("agent-free-apps", AgentFreeChanges.serializer(), AgentFreeChanges())

    /** The names of the contacts that the last tasks found, for the boost words (design D32 item 44 of sub-project 5). */
    val FOUND_CONTACTS = SettingKey("found-contacts", ListSerializer(String.serializer()), emptyList())

    /**
     * The conversion's markers per domain (spec 22.3.2 and 22.5.6; plan 8E): each converted domain by its fixed word with
     * the counts that it read. An operational setting, which "Delete all customizations" keeps.
     */
    val CUSTOMIZATION_CONVERTED = SettingKey("customization-converted", ListSerializer(ConvertedDomain.serializer()), emptyList())

    /**
     * The owner's switch "Suggest memories, instructions and skills" (spec 22.8 and 22.3.2; D49; plan 8H, "Changes to the
     * design" 17), on by default: an operational setting outside the store's key, which "Delete all customizations" keeps.
     */
    val LEARNING_SUGGESTIONS = SettingKey("learning-suggestions", Boolean.serializer(), true)

    /** The owner's folder: its grant, state and backoff (spec 22.3.2, `CUSTOMIZATION_FOLDER`; plan 8D). */
    val CUSTOMIZATION_FOLDER = SettingsFolderStore.FOLDER

    /** The scan's cursor of the owner's folder (spec 22.9.1; plan 8D). */
    val CUSTOMIZATION_SCAN = SettingsFolderStore.SCAN

    /** Which of Copilot's cache fields the requests carry (design D5 of sub-project 5); only the hook `agent-cache` changes it. */
    val AGENT_CACHE_FIELDS = SettingKey("agent-cache-fields", CacheFields.serializer(), CacheFields.ALL)

    // sub-project 5C: keys

    /** The apps whose screenshots may go to a provider without the question, per app and provider (design D20 of sub-project 5). */
    val SCREENSHOT_APPROVALS = SettingKey(
        "screenshot-approvals",
        dev.kestrel.app.agent.eyes.ScreenshotApprovalList.serializer(),
        dev.kestrel.app.agent.eyes.ScreenshotApprovalList(),
    )

    // release plan: keys

    /** The voice and the network that the owner chose for the download of the models (release plan). */
    val MODEL_DOWNLOAD = SettingKey("model-download", ModelDownloadSetting.serializer(), ModelDownloadSetting())

    // sub-project 6C: keys

    /** The Advanced page's settings: the owner's choice for "Mark untrusted text" (design D13 of sub-project 6). */
    val ADVANCED = SettingKey("advanced", AdvancedSettings.serializer(), AdvancedSettings())

    /** The choice of the page "Network access" (spec 15, D55), restricted until the owner changes it. */
    val NETWORK_ACCESS = SettingKey("network-access", NetworkAccess.serializer(), NetworkAccess.RESTRICTED)

    /** "Allow screenshots of Kestrel" on the Safety page (D35), off until the owner turns it on. */
    val ALLOW_SCREENSHOTS = SettingKey("allow-screenshots", Boolean.serializer(), false)

    // sub-project 7: keys

    /**
     * The owner's choices for conversations (design 13 of sub-project 7): the quiet time, the follow-up window, spoken
     * replies to typed commands, how long past conversations are kept, and a goal's limits per round. Plan 7C's purge job
     * reads the retention; plan 7F's Conversations page writes them.
     */
    val CONVERSATIONS = SettingKey("conversations", ConversationSettings.serializer(), ConversationSettings())

    /** Kestrel's updates (D57): the owner's switch, what GitHub named and what Kestrel said of it. */
    internal val UPDATES = SettingKey("updates", UpdateSetting.serializer(), UpdateSetting())
}

/**
 * The last model list of the profile [profileId], in a setting of its own, because lists of hundreds of rows should not be
 * rewritten at every change of a profile. Deleting a profile writes an empty list (design D13 of sub-project 4).
 */
fun SettingKeys.providerModels(profileId: String): SettingKey<ModelList> =
    SettingKey("provider-models-$profileId", ModelList.serializer(), ModelList())

/** Wires Kestrel's parts together by hand; there is no dependency-injection framework (design spec, section 17). */
class AppGraph(context: Context) {
    private val appContext: Context = context.applicationContext

    /**
     * Handles the failures of background work: a failed job is written to logcat instead of ending the app's process.
     * Only the error's classes and stack frames are written, because a message can contain screen text, and each error
     * of the chain of causes gets its own entry, because Android's log cuts an entry after about 4 KB.
     */
    val errors = CoroutineExceptionHandler { _, error ->
        for ((index, part) in error.describeWithoutMessagesByCause().withIndex()) {
            Log.e(TAG, if (index == 0) "A background task failed: $part" else part)
        }
    }

    /** Background work, whose failures go to [errors]. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + errors)

    /**
     * Logs a failure that Kestrel handled, after a fixed description of what failed: only the error's classes and stack
     * frames, one entry for each error of the chain of causes, as [errors] does (section 13.5).
     */
    private val reportFailure: (String, Throwable) -> Unit = { what, error ->
        for ((index, part) in error.describeWithoutMessagesByCause().withIndex()) {
            Log.w(TAG, if (index == 0) "$what failed: $part" else part)
        }
    }

    /** Logs a failure that Kestrel handled, as [reportFailure] does, for the parts that AppGraph does not build. */
    internal fun report(what: String, error: Throwable) = reportFailure(what, error)

    private val store = PrivacyStore(context)
    val logs = store.logs
    val settings = store.settings

    /** Whether the owner allows screenshots of Kestrel's screens now (D35); not while his choice is not read or cannot be. */
    internal val screenshotsAllowed: StateFlow<Boolean> by lazy {
        settings.observe(SettingKeys.ALLOW_SCREENSHOTS)
            .catch { error -> report("Reading whether screenshots are allowed", error) }
            .stateIn(scope, SharingStarted.Eagerly, false)
    }
    val networkPolicy = NetworkPolicy()

    // Built on first use: building the HTTP client on the main thread made Kestrel miss Android's start-up deadline
    // on a busy emulator just after it booted. Its log writes each request's entry at the request's start and completes
    // it at its end, in [scope] (design D14 of sub-project 6).
    val network: NetworkGateway by lazy { NetworkGateway(networkPolicy, appContext, networkClock, log = NetworkLogWriter(logs, scope)) }

    /**
     * The app's one network time (plan 9B, decision 8): the time against which the gateway checks certificates and the
     * providers judge credentials. It is the device's clock; only a debug build's benchmark clock on kestrel-aw replaces it.
     */
    val networkClock = NetworkClock()

    /**
     * The providers' requests (design spec, sections 7.4 and 13.1): each one goes through the network gateway, carries its
     * task and the path for the network log as tags and Kestrel's User-Agent when it names no other, and a request that the
     * allowlist refuses becomes ProviderError.NotAllowed. Built on first use, like the gateway.
     */
    val providerHttp: ProviderHttp by lazy { providerHttpOver(network.callFactory) }

    /** Kestrel's version as its User-Agent names it. */
    private val versionName: String by lazy { appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "0" }

    /**
     * The providers' requests by [providerHttp]'s one rule, over [calls]: the gateway's call factory, or one that wraps it,
     * as the debug hook provider-live's agent case does to read an error reply's identifiers (plan 9A, Task 2).
     */
    internal fun providerHttpOver(calls: Call.Factory): ProviderHttp = ProviderHttp(
        calls = calls,
        decorator = { builder, meta ->
            meta.taskId?.let { builder.tag(TaskTag::class.java, TaskTag(it)) }
            meta.logPath?.let { builder.tag(LogPathTag::class.java, LogPathTag(it)) }
            if (builder.build().header("User-Agent") == null) builder.header("User-Agent", "Kestrel/$versionName")
        },
        classify = { error -> if (error is BlockedRequestException) ProviderError.NotAllowed else null },
        clock = networkClock::nowMillis,
    )

    /** The provider catalog that the app bundles (design spec, section 10.2), read from the assets on first use. */
    val catalog: Catalog by lazy { BundledCatalog.read(appContext) }

    /** The providers' credentials, encrypted under their own key (design spec, section 10.7). */
    val credentialVault: CredentialVault by lazy { StoredCredentials(store.credentials) }

    // sub-project 7C: archive

    /**
     * The conversations as :core:conversation keeps and searches them (design 9.1 to 9.4 of sub-project 7), on
     * :core:privacy's encrypted tables under their own key. There is one, so that the index of past conversations and the
     * open conversation that it keeps in memory follow every change: plan 7D's engine, search and local requests use it. It
     * rebuilds a lost index in [scope]. What it notes goes into the activity log by its kind only (design 9.2).
     */
    internal val conversationStore: ArchivedConversationStore by lazy {
        ArchivedConversationStore(
            archive = OwnerHistory.archive(
                table = store.conversations,
                deleteStored = store::deleteHistory,
                foundContacts = recentContacts,
                forgetOutcome = outcomes::deleted,
                report = reportFailure,
            ),
            scope = scope,
        ) { note -> logs.post(archiveEntry(note), scope) }
    }

    /**
     * The transcript's events of every conversation (spec 22.2; plan 8A), on :core:privacy's encrypted table under the
     * conversations' key; the engine is its only writer, and plan 8B's screen reads it. Its events go with their
     * conversations, so the retention below and every deletion take them.
     */
    internal val conversationTranscript: TranscriptStore by lazy { TranscriptStore(RoomTranscriptArchive(store.transcript)) }

    private val conversationRetention: Retention by lazy { Retention(conversationStore, AndroidConversationClock, reportFailure) }

    /**
     * Purges the closed conversations past the owner's retention (design 9.3 of sub-project 7): at once, once a day, and at
     * each change of the retention; a failed purge is logged by its classes only, and the job goes on. It reads keptDays,
     * the retention within its choices, so that a damaged stored value can never purge every conversation. KestrelApplication
     * runs it for the life of the process, with the accessibility service on or off.
     */
    internal suspend fun keepPurgingConversations() {
        conversationRetention.keepPurging(settings.observe(SettingKeys.CONVERSATIONS).map { it.keptDays })
    }

    /** The activity log's entry for what the store of conversations noted, which names no conversation (design 9.2 of sub-project 7). */
    private fun archiveEntry(note: ArchiveNote): ActivityEvent =
        when (note) {
            ArchiveNote.CONVERSATION_DELETED -> ActivityEvent(ActivityKind.ERROR, "A conversation could not be read, so Kestrel deleted it")
            ArchiveNote.INDEX_REBUILT -> ActivityEvent(ActivityKind.NOTE, "The index of past conversations could not be used, so Kestrel rebuilt it from the conversations")
            ArchiveNote.INDEX_FAILED -> ActivityEvent(ActivityKind.ERROR, "Kestrel could not read the index of past conversations and tries again later")
            ArchiveNote.KEY_NOT_ERASED -> ActivityEvent(ActivityKind.ERROR, "Kestrel deleted the past conversations but could not erase their key, which it erases before it stores anything new")
        }

    private val appliedSetting = MutableStateFlow<ProvidersSetting?>(null)

    /**
     * The provider setting whose hosts the network allowlist holds, null until the first update after the start. Plan 4C's
     * ProfileClient waits for it before a request, so that a new profile's hosts are allowed first.
     */
    val appliedProviders: StateFlow<ProvidersSetting?> = appliedSetting.asStateFlow()

    init {
        keepProviderHosts()
    }

    /**
     * Keeps the allowlist in step with the stored profiles (design spec, section 13.1): at start and after each change, the
     * hosts of every profile whose borrowed sign-in is on go to the allowlist and the local servers to its list of local
     * servers, and then the applied setting is published. Every failure but a cancellation is logged by its classes only,
     * and the job keeps running: the next change tries a failed update again, and a failed read of the setting is read
     * again after a pause (ProviderAllowlist.keep).
     */
    private fun keepProviderHosts() {
        scope.launch {
            ProviderAllowlist.keep(settings.observe(SettingKeys.PROVIDERS), { catalog }, networkPolicy, { appliedSetting.value = it }, reportFailure)
        }
    }

    /**
     * The providers' sign-ins, credentials and clients, which the Providers page and sub-project 5 use (design D9 to D13
     * of sub-project 4). Built on first use, because it reads the catalog.
     */
    // Named in full, because the design gives this plan only the marker's place in AppGraph.kt.
    internal val providers: dev.kestrel.app.providers.ProviderGraph by lazy {
        dev.kestrel.app.providers.ProviderGraph(
            appContext, scope, settings, { catalog }, { providerHttp }, credentialVault, appliedProviders, networkPolicy, reportFailure, clock = networkClock::nowMillis,
        )
    }

    // Plan 4C: provider graph

    // sub-project 5B: agent

    /** The agent's eyes for look_closer (design D20): NoEyes until plan 5C's block below sets them. Each round reads it. */
    internal var agentEyes: EyesPort = NoEyes

    /**
     * ScreenPort.showBadges and hideBadges (design D20's third step): they do nothing until plan 5C's block below sets
     * them to ScreenSession's. AppScreenPort calls them with the session that is connected when the step runs.
     */
    internal var showAgentBadges: suspend (ScreenSession, List<dev.kestrel.agent.port.Badge>) -> Unit = { _, _ -> }
    internal var hideAgentBadges: suspend (ScreenSession) -> Unit = { }

    /**
     * The names of the contacts that the owner's recent tasks found (D32 item 44 of sub-project 5; plan 8F), which the agent
     * adds, the boost words read and "Delete history" deletes.
     */
    internal val recentContacts: RecentContactsStore by lazy { RecentContactsStore(settings) }

    /**
     * The owner's rows of customizations (plan 8C), which his store and his conversion use, and which the debug hook
     * `owner-check` hashes its usage rows from (plan 8H, Task 10).
     */
    internal val customizationRows: CustomizationRows by lazy { RoomCustomizationRows(store.customizations) }

    /** The owner's store of customizations (main spec 22.3; plan 8C): the rounds, the Customizations screen and its transfers use it. */
    internal val customizations: CustomizationStore by lazy {
        CustomizationStore(CustomizationContext.Owner, customizationRows, System::currentTimeMillis, LearningGroupSteps.all)
    }

    /** The owner's suggestions, route lines and memory entries (spec 22.5.7 and 22.8.1; plans 8E and 8H), which the transcript's card and the Review tab answer. */
    internal val suggestions: SuggestionDesk by lazy { SuggestionDesk(customizations) }

    /**
     * The one draft of each skill offer at a time (spec 22.8.1; plan 8H, review I2), in the app's [scope], which the Review
     * tab, the transcript's card and the yes by voice share; each draft's call goes to the activity log under its own task id,
     * and a staged draft counts among the changes to review at once (Task 9's review, M1).
     */
    internal val skillDrafts: SkillDrafts by lazy { SkillDrafts(scope, { taskId -> LogTaskLog(taskId, { logs.append(it) }, reportFailure) }, ::refreshReviewCount, report = reportFailure) }

    /** "Draft it" on a skill offer of the owner's (plan 8H), which every screen uses. */
    internal val skillDrafting: SkillDrafting by lazy { SkillDrafting(this) }

    /** The store whose skills the conversation field's `/` list offers (spec 22.6.3; plan 8F); a debug build's device test may set its own. */
    internal val startableStore: StartableStore by lazy { StartableStore(debuggable) { customizations } }

    /** The Skills tab's "Run" hands its `/name ` to the conversation screen's field here (spec 22.3.7 and 22.6.3; plan 8F). */
    internal val composerHandoff = ComposerHandoff()

    /**
     * The folders that the owner's must stay apart from (spec 22.4.2): none in a release build; a debug build installs the
     * open evaluation sessions' folders (Task 10 of plan 8D).
     */
    @Volatile
    internal var ownerApart: suspend () -> List<FolderTree> = { emptyList() }

    /**
     * The one lock of every folder's ownership in this process (plan 8D, review I5): the owner's choice here, and in a
     * debug build every evaluation session's choice and cleanup, run inside it.
     */
    internal val folderOwnership = FolderOwnership()

    private val folderGrants by lazy { SafGrants(appContext.contentResolver) }

    private val ownerFolderSync: FolderSync by lazy {
        FolderSync(customizations, SettingsFolderStore(settings), folderGrants, { SafFolder(appContext.contentResolver, it.tree) }, System::currentTimeMillis)
    }

    private val ownerFolderChoice: FolderChoice by lazy {
        val random = SecureRandom()
        FolderChoice(
            ownerFolderSync, SettingsFolderStore(settings), folderGrants, { SafFolder(appContext.contentResolver, it.tree) },
            SafTreeRelations(appContext.contentResolver), { ownerApart() }, { emptySet() }, Ids::random,
            { size -> ByteArray(size).also(random::nextBytes) }, folderOwnership,
        )
    }

    /**
     * The one body of every sync of the owner's folder (plan 8D; review round 3, I2): the grant changes that a process's
     * end left first ([FolderChoice.recover]), so the first sync after a start does it before anything else; then the
     * sync; then [afterOwnerSync], which Task 9 fills. Later tasks change only [afterOwnerSync], never this order.
     */
    private val ownerFolderPass: FolderPass by lazy { FolderPass(ownerFolderChoice::recover, ownerFolderSync::sync, ::afterOwnerSync) }

    /** What follows each sync of the owner's folder: the review count, and the screen's refresh (plan 8D). */
    private suspend fun afterOwnerSync() {
        refreshReviewCount()
        synced.emit(Unit)
    }

    /** When the owner's folder is scanned (spec 22.4.3; plan 8D). */
    internal val folderScheduler: FolderScheduler by lazy {
        FolderScheduler(scope, ownerFolderPass::run, reportFailure)
    }

    /** The owner's folder (spec 22.4; plan 8D): the Customizations screen and the setup step use it. */
    internal val ownerFolder: ContextFolder by lazy { ContextFolder(ownerFolderSync, ownerFolderChoice, folderScheduler::changed) }

    private val pendingReviews = MutableStateFlow(0)

    /** How many candidates wait for the owner's review (spec 22.4.3: "2 changes to review" on the conversation screen). */
    internal val reviewCount: StateFlow<Int> = pendingReviews.asStateFlow()

    private val synced = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Each end of a sync of the owner's folder, which an open Customizations screen reads again (plan 8D). */
    internal val folderSynced: SharedFlow<Unit> = synced.asSharedFlow()

    /** Reads the count again: after each scan of the owner's folder and each change on the Customizations screen. */
    internal suspend fun refreshReviewCount() {
        pendingReviews.value = customizations.view().pending.size
    }

    /** The owner's switch "Suggest memories, instructions and skills" (spec 22.8; plan 8H), which his rounds and the Review tab read. */
    internal val learningSwitch: LearningSwitch by lazy { LearningSwitch(settings) }

    /** Which customizations each round reads (spec 22.5.2 and 22.9.1); a debug build's hooks install the evaluation's sessions. */
    internal val roundCustomizations: RoundCustomizations by lazy {
        RoundCustomizations(
            CustomizationSpace(CustomizationContext.Owner, customizations, recentContacts, screenshotApprovals, ownerFolder, learningSwitch::on, learningSwitch.routes) { RoundOverrides.NONE },
            scope,
            reportFailure,
        )
    }

    /**
     * Converts the owner's old memory into his store before its first use (spec 22.5.6; plan 8E); `KestrelApplication`
     * calls it right before the conversation's restore, so before any input.
     */
    internal suspend fun convertMemory() {
        ConversionStart(customizationRows, System::currentTimeMillis, { logs.post(it, scope) }, reportFailure).run()
    }

    /**
     * One transaction of the owner's settings, strict, as the conversion's (plan 8E): the debug build's removal of plan 8C's
     * canaries from the old memory keys before [convertMemory] (review I2 of Task 11).
     */
    internal val ownerSettings: SettingsTransaction by lazy { ArchiveSettings(store.customizations) }

    /**
     * The share's zips in Kestrel's cache (spec 22.3.8), which the Customizations screen writes; each goes when its share
     * sheet returns, or an hour later in [scope], and each start of Kestrel sweeps those that an earlier process left.
     */
    internal val customizationShares: ShareCache by lazy { ShareCache(File(appContext.cacheDir, ShareCache.FOLDER), System::currentTimeMillis, scope) }

    /** Where the Customizations screen records a failure that it handled, by its classes only, and its notes for the activity log. */
    internal val customizationsLog: CustomizationsLog = object : CustomizationsLog {
        override fun failure(error: Throwable) {
            reportFailure("The Customizations screen", error)
        }

        override fun note(note: CustomizationNote) {
            logs.post(customizationEntry(note), scope)
        }
    }

    /** The activity log's entry for what the Customizations screen noted, which names no file. */
    private fun customizationEntry(note: CustomizationNote): ActivityEvent =
        when (note) {
            CustomizationNote.KEY_NOT_ERASED ->
                ActivityEvent(ActivityKind.ERROR, "Kestrel deleted all customizations but could not erase their key, which it erases before it stores anything new")
        }

    /**
     * What the conversation and a goal's rounds need from Android (design 5.5 of sub-project 7): the question card,
     * the bar, the touch watcher, the other apps' audio, the hand-overs that end by themselves and Android's permission
     * dialog. Kestrel's own pages for the owner open through the screen session, as notification access during its
     * hand-over; the agent's launches go only through the launch check and AppScreenPort.
     */
    private val ownerSupport: AndroidOwnerSupport by lazy {
        AndroidOwnerSupport(
            context = appContext,
            sessions = screen,
            bar = feedbackBar,
            open = { intent -> screen.value?.actions?.openIntent(intent) is ActionResult.Done },
            calls = { phoneSignals.callStates() },
            screens = phoneSignals.screenStates(),
            status = phoneSignals::screenStatus,
        )
    }

    /** The backstop against a call that the agent placed (design D13 of sub-project 5): the rounds and the signals share it. */
    private val callBackstop: CallBackstop by lazy { CallBackstop(AndroidCallApi(appContext), SystemClock::elapsedRealtime) }

    private val debuggable: Boolean get() = appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /**
     * A task's models and the models that a conversation may pin (spec 22.2.6; plan 8B): the rounds and the conversation
     * screen's picker read them by one rule.
     */
    internal val appModels: AppModels by lazy {
        AppModels(
            { providers },
            appliedProviders,
            { profileId -> providers.models(profileId).models },
            agentCache,
            reportFailure,
        )
    }

    /** Which of Copilot's cache fields the agent's requests carry (design D5 of sub-project 5): one state for every task. */
    internal val agentCache: CacheState by lazy { CacheState { settings.get(SettingKeys.AGENT_CACHE_FIELDS) } }

    /** Chooses a round's model, including the debug script of its resolved space. */
    internal val roundModels: RoundModels by lazy {
        RoundModels(debuggable, { settings.get(SettingKeys.AGENT_LIVE_SESSION) }, appModels::port, appModels::runChoice)
    }

    // Built on first use, like the gateway.
    private val webClient: WebClient by lazy { WebClient(network, versionName) }

    private val pageRenderer: PageRenderer by lazy { PageRenderer(appContext, webClient) }

    /** The web access of a round with Full network access (D55). */
    private val webAccess = WebAccess(networkPolicy::openWeb, { address, taskId -> webClient.get(address, taskId) }, { page, taskId -> pageRenderer.render(page, taskId) })

    /** The file tools of a round, which stay out of the folder that the owner chose for his customizations (D56). */
    private val roundFiles = RoundFiles(appContext, FileAccess(appContext), { SharedFileProvider.address(appContext, it) }) { SettingsFolderStore(settings).setting().record?.let { ExternalStorageIds.primaryPath(it.tree) } }

    /** What each round of a goal needs from Kestrel's parts (design 5.5 and 7.1 of sub-project 7); the debug hooks read it. */
    internal val goalEnvironment: AppGoalEnvironment by lazy {
        AppGoalEnvironment(
            context = appContext,
            session = { screen.value },
            settings = settings,
            customizations = roundCustomizations,
            appendLog = { logs.append(it) },
            models = roundModels,
            goneModel = appModels::goneSentence,
            watcher = ownerSupport,
            backstop = callBackstop,
            eyes = { agentEyes },
            showBadges = { session, badges -> showAgentBadges(session, badges) },
            hideBadges = { session -> hideAgentBadges(session) },
            webAccess = webAccess,
            roundFiles = roundFiles,
            knownNames = { contacts.contacts().orEmpty().flatMap { it.names }.toSet() },
            debuggable = debuggable,
            scope = scope,
            report = reportFailure,
        )
    }

    /** The Conversations page's choices as stored (design 13 of sub-project 7): the conversation's restore waits for them. */
    private val storedSettings: Flow<ConversationSettings>
        get() = storedConversationSettings(settings.observe(SettingKeys.CONVERSATIONS), reportFailure)

    /** The same choices as a value, for the search's retention and the follow-up window, which read them at once. */
    private val conversationSettings: StateFlow<ConversationSettings> by lazy {
        storedSettings.stateIn(scope, SharingStarted.Eagerly, ConversationSettings())
    }

    /** The search over past conversations (design 9.5 of sub-project 7), within the owner's retention. */
    private val conversationSearch: HistorySearch by lazy {
        HistorySearch(conversationStore, { conversationSettings.value.keptDays }, AndroidConversationClock)
    }

    /** The conversation screen's past conversations (design 9.5 of sub-project 7; plan 7F), within the owner's retention. */
    internal val pastConversations: PastConversations by lazy {
        PastConversations(conversationStore, conversationSearch, conversations, { conversationSettings.value.keptDays }, AndroidConversationClock, reportFailure, outcomes::deleted)
    }

    /**
     * The recordings of the runs' uses, which every round's agent starts (plan 8H, "Changes to the design" 23), counted
     * until each write has returned, also after its run stopped waiting for it (gate 8H-3).
     */
    internal val useRecordings = UseRecordings()

    private val goalRunner: GoalRunner by lazy {
        GoalRunner(goalEnvironment, screenTurns, conversationSearch, AndroidConversationClock, reportFailure, skillDrafts, useRecordings)
    }

    /**
     * The one card of each question, whichever channel asks it (design 10.3 of sub-project 7; plan 7F): the overlay while
     * the conversation screen is not in front, and the screen's copy while it is.
     */
    internal val cardDesk: CardDesk by lazy { CardDesk(ownerSupport, scope, reportFailure, notice = { text -> feedbackBar.show(text) }) }

    /**
     * Kestrel's feedback bar with its one writer (design 6.6 and 10.5 of sub-project 7; plan 7F): listening's texts, the
     * text channel's words, the owner's parts' release of a question's text and a goal's progress. One main-thread task per
     * call, in order, so that an earlier text never replaces a later one.
     */
    internal val feedbackBar: OwnedBar by lazy {
        OwnedBar(
            object : FeedbackBar {
                override fun show(text: String, keep: Boolean) {
                    scope.launch(Dispatchers.Main) { screen.value?.showFeedback(text, keep) }
                }

                override fun release() {
                    scope.launch(Dispatchers.Main) { screen.value?.releaseFeedback() }
                }

                override fun hide() {
                    scope.launch(Dispatchers.Main) { screen.value?.hideFeedback() }
                }
            },
            scope,
            SystemClock::uptimeMillis,
        )
    }

    /** Android's permission dialog for Kestrel's own permissions (design D12 of sub-project 5), which both channels show. */
    private val permissionDialog = PermissionDialog { permissions -> PermissionActivity.ask(appContext, permissions) }

    /**
     * Kestrel's own voice while it is off, for a typed conversation's spoken replies (design 10.6 and 11 of sub-project 7),
     * inside the goal service's mediaPlayback; the device tests watch its replies through [ownVoicePlayback].
     */
    internal val offVoice: AppOffVoice by lazy {
        AppOffVoice(
            load = playerVoices(appContext, voice, voiceSpeed::value),
            options = { settings.get(SettingKeys.VOICE).options() },
            foreground = { block -> goalForeground.whileSpeaking(block) },
            scope = scope,
            report = reportFailure,
            playback = { voice -> ownVoicePlayback?.invoke(voice) ?: voice },
            voiceClosed = { engineMemory.enginesClosed() },
            mayTalk = ::mayTalk,
        )
    }

    /**
     * Device tests only: what Kestrel's own voice plays each reply on, such as a watch that holds a question's spoken copy
     * until the test lets it go (plan 7F). Null, and so the loaded voice itself, outside those tests.
     */
    @Volatile
    internal var ownVoicePlayback: ((LoadedVoice) -> LoadedVoice)? = null

    /**
     * Starts the call watch once the owner has granted READ_PHONE_STATE, also outside Kestrel (section 8.7): the
     * conversation screen and the settings app check it as they come to the front (review B-M2 of plan 7F).
     */
    internal val phoneStateGrant: PhoneStateGrant by lazy {
        PhoneStateGrant({ appContext.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED }, listening::watchCalls)
    }

    /** The newest task's outcome as a notification, for an owner who looks elsewhere (spec 14.6). */
    internal val outcomes: OutcomeBoard by lazy {
        OutcomeBoard({ notice -> GoalNotification.postOutcome(appContext, notice) }, { GoalNotification.clearOutcome(appContext) })
    }

    /** The owner's speed of Kestrel's voice, which a loaded voice reads at each reply (spec 8.4). */
    private val voiceSpeed: StateFlow<Float> by lazy {
        settings.observe(SettingKeys.VOICE).map { it.options().speed }.catch { error -> report("Reading the voice's speed", error) }
            .stateIn(scope, SharingStarted.Eagerly, VoiceOptions().speed)
    }

    /** The phone's own silence, which decides whether Kestrel speaks when the owner did not (spec 8.4). */
    private val phoneSound: AndroidPhoneSound by lazy { AndroidPhoneSound(appContext) }

    private fun mayTalk(): Boolean = TalkBack.may(phoneSound.read())

    /** The conversation's voice (design 11 of sub-project 7), over the Orchestrator, with its own voice while Kestrel is off. */
    private val voiceChannel: VoiceChannel by lazy {
        VoiceChannel(listening.voicePath, ownerSupport, cardDesk, ownerSupport, ownerSupport, permissionDialog, offVoice, ::mayTalk, { TalkBack.onlyTheOwnerHears(phoneSound.read()) })
    }

    /**
     * The conversation's text channel (design 10, 11 and 12.2 of sub-project 7): the conversation screen's typed words and
     * buttons, and, through the card desk, the cards of a typed conversation's questions and hand-overs, and of every
     * question while Kestrel is off. It reaches the engine only through lambdas, because the engine is built with it.
     */
    internal val textChannel: TextChannel by lazy {
        TextChannel(
            bar = feedbackBar,
            screen = ownerSupport,
            cards = cardDesk,
            handOvers = ownerSupport,
            permissions = permissionDialog,
            replies = ReplyScreen { question -> ConversationActivity.reply(appContext, question) },
            conversation = object : TypedConversation {
                override fun view(): ConversationView = conversations.view.value

                override fun submit(input: OwnerInput) = conversations.submit(input)

                override fun replyOpened(question: Int) = conversations.replyOpened(question)

                // Kestrel turns on first, as with the tile; the voice asks once its engines have loaded (spec 12.4).
                override fun answerAloud(question: Int) {
                    listening.send(Event.Start())
                    conversations.answerAloud(question)
                }

                override fun composing(active: Boolean) = conversations.composing(active)
            },
            names = names::value,
        )
    }

    /**
     * Debug builds only: the hooks' watcher of the conversation's steps (design 14.4 of sub-project 7), which CommandTags
     * reads. Null, and so nothing, outside the debug hooks.
     */
    @Volatile
    internal var conversationSteps: ((ConversationEvent, ConversationState, MachineStep) -> Unit)? = null

    /**
     * How the goal notification's buttons take the number of a tap among the owner's inputs (`GoalActionReceiver`): the
     * next number ([ButtonActs.PLAIN]). Debug builds install, at the process's start, a form that also notes the number of
     * the debug hooks' own press in the shade as theirs (plan 7G).
     */
    @Volatile
    internal var buttonActs: ButtonActs = ButtonActs.PLAIN

    /**
     * How the conversation's timers end (design 6.2 of sub-project 7): [TimerSource.REAL], each at its own length, in every
     * build and every run except the device tests, which set the debug `HeldTimers` to hold a timer and end it when they
     * choose (plan 7G), and put [TimerSource.REAL] back.
     */
    @Volatile
    internal var conversationTimers: TimerSource = TimerSource.REAL

    /**
     * The conversation (design 5 and 5.6 of sub-project 7): it takes the owner's spoken inputs from Listening, runs goals
     * and Kestrel's own requests, speaks through the voice channel and keeps the archive. KestrelApplication restores it
     * once at the process start; inputs wait for the restore. It reaches Listening only through lambdas and flows, because
     * Listening is built first. Its text channel takes the conversation screen's typed words and shows the cards (plan 7F).
     */
    internal val conversations: ConversationEngine by lazy {
        ConversationEngine(
            pendingInputs = pendingInputs,
            scope = scope,
            store = conversationStore,
            transcript = conversationTranscript,
            goals = goalRunner,
            local = LocalRequests(
                { options -> roundCustomizations.memoryWrites(options) },
                conversationStore,
                conversationSearch,
                goalRunner::saveRoutine,
                AndroidConversationClock,
                updates,
                reportFailure,
            ),
            channels = mapOf(InputChannel.VOICE to voiceChannel, InputChannel.TEXT to textChannel),
            permissions = { permissions -> Permissions.granted(appContext, permissions) },
            settings = storedSettings,
            testMode = settings.observe(SettingKeys.SAFETY).map { it.testMode },
            kestrelOn = listening.kestrelOn,
            clock = AndroidConversationClock,
            report = reportFailure,
            onStep = { event, state, step ->
                // Plan 7F: the owner's Stop, however it came (spoken, typed, on the screen or on the notification), stops
                // the voice session's speech and Kestrel's own voice, and the words that came before it go unspoken.
                if (event is ConversationEvent.Input && event.input.intent == InputIntent.Stop) voiceChannel.stopSpeech()
                outcomes.stepped(state, step)
                conversationSteps?.invoke(event, state, step)
            },
            timers = { timer, millis -> conversationTimers.start(timer, millis) },
            alarm = AndroidWakeAlarm(appContext.getSystemService(AlarmManager::class.java), reportFailure),
            mayTalk = ::mayTalk,
        ).also(::followConversation)
    }

    // The voice reads the conversation's view, the phone's lock and calls reach the conversation while it is open (design
    // 5.5 and 6.5 of sub-project 7), and the goal service follows its goal, with the held goal's notification that Kestrel
    // posts without the service after a refusal (design 10.6; plan 7E).
    private fun followConversation(engine: ConversationEngine) {
        scope.launch { engine.view.forVoice().collect { view -> listening.send(Event.ConversationChanged(view)) } }
        scope.launch { ConversationSignals(phoneSignals, AndroidClockChanges(appContext), callBackstop, scope, engine::signal, reportFailure).follow(engine.view) }
        scope.launch { goalForeground.follow(engine.view) }
        scope.launch { goalForeground.posted.collect { notice -> GoalNotification.post(appContext, notice) } }
        // Design 10.5 of sub-project 7: the bar shows a goal's progress, and that it is held, for both channels, through its
        // one writer.
        scope.launch { GoalBar.follow(engine.view) { text -> feedbackBar.progress(text) } }
        // "Delete all past conversations" runs in the engine's scope, so its end comes from there and not from the page that asked.
        scope.launch { engine.allPastDeletion.collect { if (it == AllPastDeletion.Ended(PastDeletion.DELETED)) outcomes.deleted() } }
    }

    /**
     * The goal service's coordinator (design 10.6 of sub-project 7; plan 7E): it starts GoalService for every open goal,
     * with listening on or off, and again at each start or resume of the goal's work, and a start that Android refuses
     * holds the goal of the command that asked for it. GoalService, the notification's receiver and the debug hooks read it.
     */
    internal val goalForeground: GoalForeground by lazy {
        GoalForeground(
            start = {
                goalStartGate?.invoke()
                GoalService.start(appContext)
            },
            holdGoal = { command -> conversations.backgroundRefused(command) },
            sdk = Build.VERSION.SDK_INT,
            report = reportFailure,
        )
    }

    /**
     * Debug builds only: the gate that every start of the goal service passes first. The debug hooks install it, so that
     * `goal-control do=refuse` refuses the next start as Android does, and Task 8 of plan 7E checks the held goal's
     * notification that Kestrel posts without the service, and a tap on it that starts Kestrel's process. Null in a release
     * build, where only Android refuses a start.
     */
    @Volatile
    internal var goalStartGate: (() -> Unit)? = null

    /**
     * How Kestrel's previous process ended, read once per process for listening's restore, the conversation's restore and
     * the check of the accessibility service (section 8.5; plan 7E).
     */
    internal val previousExit: PreviousExit by lazy { PreviousExit(AndroidExitRecords(appContext, storedUpdates), reportFailure) }

    // One for both of its users, because its lock keeps their changes apart.
    private val storedUpdates by lazy { StoredUpdates(settings) }

    /** At the start, tells the owner when his stop left Kestrel's accessibility service unbound (section 14.6). */
    internal val unboundServiceCheck: UnboundServiceCheck by lazy {
        UnboundServiceCheck(
            service = { AccessibilitySettings.kestrel(appContext) },
            notify = problems::accessibilityServiceOff,
            bootedAt = { System.currentTimeMillis() - SystemClock.elapsedRealtime() },
            main = Dispatchers.Main,
        )
    }

    /** After an update of Kestrel, tells the owner when listening did not come back (D57). */
    internal val listeningAfterUpdate: ListeningAfterUpdate by lazy {
        ListeningAfterUpdate({ settings.get(SettingKeys.LISTENING).mode }, { listening.kestrelOn.value }) { problems.show(StopReason.UPDATED) }
    }

    /** Kestrel's update of itself (D57), which the page About Kestrel and the conversation's requests use. */
    internal val updates: Updates by lazy {
        val phone = AndroidUpdatePhone(appContext, settingsInFront = { timeline.settingsInFront }, serviceOn = { screen.value != null })
        Updates(
            scope = scope,
            phone = phone,
            store = storedUpdates,
            releases = { etag -> gatewayReleases(network, versionName, phone.abis, System::currentTimeMillis).newest(etag) },
            downloader = { gatewayUpdateDownloader(network, versionName) },
            folder = File(appContext.filesDir, "updates"),
            taskRuns = flow { emitAll(conversations.view.map { it.goal != null }) }.distinctUntilChanged(),
            lessonRuns = { nameTeacher.lesson.value.phase != NamePhase.OFF },
            notices = UpdateNotification(appContext),
            clock = System::currentTimeMillis,
            report = reportFailure,
        )
    }

    // Listening gives the conversation the owner's spoken inputs and its wait for a command after "Yes?", and gets the
    // follow-up window's length from the Conversations page (design 6.6 of sub-project 7) and the switch of the sounds.
    private fun converse(listening: Listening) {
        listening.converse = { input -> conversations.submit(input) }
        listening.awaitingCommand = { active -> conversations.awaitingCommand(active) }
        scope.launch {
            conversationSettings.map { it.followUpMillis }.distinctUntilChanged().collect { listening.send(Event.FollowUpLength(it)) }
        }
        scope.launch { conversationSettings.map { it.sounds }.distinctUntilChanged().collect { listening.send(Event.Sounds(it)) } }
    }

    // sub-project 5C: eyes

    /**
     * The agent's screenshots and OCR for look_closer (design D20 of sub-project 5); the OCR models load only while it
     * reads. Its parts are found at each use, because the screen session and the model folder change while Kestrel runs.
     */
    internal val eyes: dev.kestrel.app.agent.eyes.AppEyes by lazy {
        dev.kestrel.app.agent.eyes.AppEyes({ screen.value }, { models }, { dev.kestrel.app.agent.eyes.AppEyes.closedScreens(appContext) }, ::report)
    }

    /** The approvals of the screenshot question, which the owner's rounds and the Safety page share (design D20 and D26). */
    internal val screenshotApprovals: dev.kestrel.app.agent.eyes.ScreenshotApprovals by lazy {
        dev.kestrel.app.agent.eyes.ScreenshotApprovals(settings)
    }

    init {
        agentEyes = eyes
        // look_closer's numbers (D20's third step) instead of Numbering's own; an agent's badge names no element's key.
        showAgentBadges = { session, badges -> session.showBadges(badges.map { dev.kestrel.screen.overlay.Badge(it.number, "", it.bounds) }) }
        hideAgentBadges = { session -> session.hideBadges() }
    }

    /**
     * Kestrel's speech model files, which scripts\push-models.ps1 copies into Kestrel's external files folder (design
     * spec, section 8.10). Built on first use, because it reads the manifest from the assets. The folder is found again
     * at each check and each load of the engines: while shared storage is not available, a check or a load uses a folder
     * in Kestrel's private storage, where the models count as missing, and the next one finds them once shared storage
     * is back. Every read of root and file() runs off the main thread, because finding the folder touches the disk;
     * check() switches to Dispatchers.IO itself.
     */
    val models: ModelFiles by lazy {
        ModelFiles(
            findRoot = { File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "models") },
            manifest = ModelManifest.fromAssets(appContext.assets),
            hashCache = File(appContext.noBackupFilesDir, "model-hashes.json"),
        )
    }

    /** Kestrel's speech engines, which load their models from [models] (design spec, section 8.2). */
    val voice: VoiceEngines by lazy { VoiceEngines(models, File(appContext.noBackupFilesDir, "voice")) }

    /** The download of the models from step 2 of the setup checklist (release plan): one at a time, in [scope]. */
    internal val modelDownloads: ModelDownloads by lazy { ModelDownloads(scope, ::downloadModels, reportFailure) }

    /**
     * Downloads the models that are missing or damaged through the network gateway, from the download hosts of the
     * manifest that comes with the app, which only these requests may reach (release plan). It runs in [scope], so the
     * gateway and the downloader are built off the main thread.
     */
    private suspend fun downloadModels(kokoro: Boolean, mobileData: Boolean, progress: (DownloadProgress) -> Unit) {
        networkPolicy.setModelHosts(models.manifest.downloadHosts)
        val gate = { downloadBlockedBy(networkKind(appContext), mobileData) }
        gatewayDownloader(models, network).download(kokoro, gate, progress)
    }

    private val kokoroFallback = MutableStateFlow(false)

    /**
     * Whether the owner chose Kokoro and Piper spoke instead the last time that a voice session opened in this process,
     * because Kokoro did not load (design spec, sections 8.2 and 14).
     */
    val kokoroFailed: StateFlow<Boolean> = kokoroFallback.asStateFlow()

    /**
     * Whether the voice session that loaded its voice last speaks with Piper because Kokoro is too slow on this phone (plan
     * 2E): each session's voice sets it when it has loaded, and it counts only while that session's engines are loaded
     * ([Listening.sessionPhase] is READY), so that "Try it" with Kokoro loads no second Kokoro beside it, also after a
     * tap on Kokoro forgot the stored measure.
     */
    private val kokoroSlowSession = MutableStateFlow(false)

    /** Whether the open voice session speaks with Piper because Kokoro is too slow on this phone (plan 2E). */
    internal fun sessionSpeaksPiperForSlowKokoro(): Boolean =
        listening.sessionPhase.value == SessionPhase.READY && kokoroSlowSession.value

    /** Kestrel's notifications about problems (design spec, section 14.6). */
    internal val problems: ProblemNotifications by lazy { ProblemNotifications(appContext) }

    /** The phone's own times of Kestrel's starts, sessions, reactions, turn-offs and settings (plan 2E). */
    internal val timeline = Timeline(SystemClock::elapsedRealtime)

    /**
     * The owner's options for the instant commands (design spec, sections 9.5 and 9.8), stored encrypted, which the
     * executor reads at each command: the defaults until the store has answered, and after a read that failed, which is
     * logged by its classes only.
     */
    internal val commandOptions: StateFlow<CommandOptions> by lazy {
        settings.observe(SettingKeys.COMMANDS)
            .catch { reportFailure("Reading the command options", it) }
            .stateIn(scope, SharingStarted.Eagerly, CommandOptions())
    }

    /**
     * The executor of the instant commands (design spec, section 9.5), which Listening runs on Dispatchers.IO. It works on
     * the screen through Kestrel's accessibility service while that is connected.
     */
    internal val commands: CommandRunner by lazy {
        InstantCommands(
            CommandEnvironment(
                context = appContext,
                screen = { screen.value },
                options = commandOptions,
                targets = ScreenTargets { screen.value },
                apps = launcherCatalog,
                scope = scope,
                // From the accessibility service, which Android lets start activities from the background (prototype P1),
                // with an intent that reaches the settings app also when something covers it in Kestrel's task.
                openSettings = { page, permission ->
                    val intent = MainActivity.freshIntent(appContext)
                    page?.let { intent.putExtra(MainActivity.EXTRA_PAGE, it.name) }
                    permission?.let { intent.putExtra(MainActivity.EXTRA_ASK_PERMISSION, it) }
                    appContext.startActivity(intent)
                },
                report = reportFailure,
            ),
        )
    }

    /** The owner's contacts, read only with READ_CONTACTS: the boost words' names and the names that a task may know (D13). */
    private val contacts = dev.kestrel.datatools.contacts.ContactsReader(
        dev.kestrel.datatools.contacts.contactsAccess(appContext),
        dev.kestrel.datatools.contacts.AndroidContacts(appContext.contentResolver),
        reportFailure,
    )

    /**
     * The owner's names for the recogniser's boost words (D32 item 44 of sub-project 5): the starred contacts, the keys of
     * memory's aliases and the contacts that the last tasks found.
     */
    private val ownerNames = dev.kestrel.app.listen.OwnerNames(
        contacts,
        // The owner's aliases as approved now (spec 22.5.5; plan 8E): the recogniser's boost words serve his listening, never a command's pin.
        aliases = { MemoryKeys.byKey(customizations.memory()).values.filterIsInstance<MemoryEntry.Alias>().map { it.key } },
        found = { recentContacts.names() },
    )

    private val pendingInputs = PendingInputs()

    /**
     * Kestrel's listening, one for the whole process (design spec, sections 7.2 and 7.3), so that the accessibility
     * service, the notification and the tile reach it whether or not ListeningService runs. Its thread runs one thing at a
     * time; failures are logged by their classes and stack frames only (section 13.5).
     */
    val listening: Listening by lazy {
        Listening(
            inputPending = pendingInputs::change,
            scope = scope,
            thread = Dispatchers.Default.limitedParallelism(1),
            sessions = object : VoiceSessions {
                override suspend fun open(microphone: Microphone, listener: SessionListener): Session {
                    // "Kestrel", the owner's names and the names of the apps that the launcher shows, read once in the
                    // background while the engines load (sections 8.3 and 8.5).
                    // Read at each start, so that a lesson and a new name count from the next one.
                    val called = nameStore.names.current(reportFailure).also { listeningNames.value = it }
                    val names = boostWordSource(called)
                    return VoiceSession.open(
                        appContext,
                        voice,
                        microphone,
                        listener,
                        // words() throws only a cancellation or an Error, so a failed read of the names cannot fail
                        // the session's loads.
                        boostWords = names::words,
                        // The labels on the screen before each utterance, from the newest snapshot (section 8.3).
                        screenWords = { screenLabels.words() },
                        names = called,
                        // The owner's voice, read at each start, which a change brings about ([voiceRenewal]), and his speed at
                        // each reply.
                        // The page "Voice and speech" says when Kokoro did not load or was too slow.
                        // With the session's one check of the models (section 8.10). Kokoro's one-time
                        // measure of its speed waits for the recogniser's load, so that the two never share the A71's
                        // two fast cores and a slowed measure never stores "too slow" (section 8.2).
                        loadVoice = { checked, recognizer ->
                            loadStoredVoice(
                                { settings.get(SettingKeys.VOICE) },
                                reportFailure,
                                ::kokoroKnownTooSlow,
                                { kokoro ->
                                    recognizer.join()
                                    kokoroTooSlow(kokoro)
                                },
                            ) { voice.synthesizer(it, checked, voiceSpeed::value) }.also {
                                kokoroFallback.value = it.fellBack
                                kokoroSlowSession.value = it.slow
                            }
                        },
                    )
                }
            },
            services = ListeningService.control(appContext),
            bar = feedbackBar,
            report = reportFailure,
            notices = problems,
            openSettings = { settingsOpener.open() },
            // Encrypted like every setting (section 13.4). SettingsStore reads and writes on Dispatchers.IO.
            memory = object : ModeMemory {
                override suspend fun read(): StoredMode =
                    settings.get(SettingKeys.LISTENING).let { StoredMode(it.mode, it.writtenAt, it.restoredAt) }

                override suspend fun write(mode: Mode, writtenAt: Long, restoredAt: Long?) =
                    settings.set(SettingKeys.LISTENING, ListeningSetting(mode, writtenAt, restoredAt))
            },
            previousExit = previousExit::get,
            // The wall clock, as in Android's exit records.
            clock = System::currentTimeMillis,
            // Section 8.7: the call state, while a voice session is open, from the signals that the conversation shares.
            calls = phoneSignals.callMonitor(),
            // The call commands: Android's call API with ANSWER_PHONE_CALLS, otherwise the phone app's controls through
            // the accessibility service while it runs. Listening runs them on Dispatchers.IO.
            callActions = CallActions(AndroidCallApi(appContext)) {
                screen.value?.let { session -> AndroidCallScreen(appContext, session.actions) }
            },
            commands = commands,
            turns = screenTurns,
            // Section 15: encrypted like every setting. Listening passes a change on at once.
            options = settings.observe(SettingKeys.LISTENING_OPTIONS),
            conditions = AndroidListeningConditions(appContext),
            // The owner's choice as Listening read it last, on the controller's thread, where the microphone starts.
            microphones = {
                MicCapture(appContext, earbud = { listening.currentOptions.value.earbudMicrophone }, overMedia = overSound.overMedia).also { latestMicrophone = it }
            },
            timeline = timeline,
            // Section 8.5: after Off, the closed engines' memory goes back to the system.
            enginesClosed = { engineMemory.enginesClosed() },
            // Section 22.7.2: the "Ask Kestrel?" offer's card goes through the card desk, and its answers back to Listening.
            offers = CardOffers(cardDesk, scope) { event -> listening.send(event) },
            // Section 22.7.4: the offers' counts in the activity log, without words.
            noteOffer = { note -> logs.post(ActivityEvent(ActivityKind.NOTE, note.text), scope) },
        ).also(::keepScreenFresh).also(::converse).also(::followApps).also(::followOffers).also { overSound.follow(it.currentOptions, it.kestrelOn) }
    }

    /** How Kestrel hears its owner while the phone plays (section 8.11). It is made without Listening, which it follows. */
    internal val overSound: HearingOverSound by lazy {
        HearingOverSound(
            scope,
            main = CoroutineScope(scope.coroutineContext + Dispatchers.Main),
            playing = SpeakerMedia.follow(appContext),
            consent = PlaybackConsent(appContext, ListeningService::shareSound, reportFailure),
            offer = SoundOfferNotification(appContext),
            report = reportFailure,
        )
    }
    private fun boostWordSource(names: CalledNames) = BoostWordSource(LauncherAppLabels(appContext), ownerNames, names.own, reportFailure)

    /**
     * Kestrel's names, with what it learned of how its owner says them while the speech models are those that learned it
     * (section 8.3).
     */
    private val nameStore = object : NameStore {
        override val names: Flow<CalledNames> = combine(settings.observe(SettingKeys.LEARNED_NAME), settings.observe(SettingKeys.OWN_NAME)) { learned, own ->
            CalledNames.of(learned, own, nameModels())
        }.flowOn(Dispatchers.IO)

        override suspend fun keepLearned(learned: LearnedName) = settings.set(SettingKeys.LEARNED_NAME, learned)

        override suspend fun keepOwn(own: OwnName) = settings.set(SettingKeys.OWN_NAME, own)
    }

    /** Kestrel's names now, for the words typed on its own screen. */
    internal val names: StateFlow<CalledNames> by lazy {
        nameStore.names.catch { error -> report("Reading Kestrel's names", error) }.stateIn(scope, SharingStarted.Eagerly, CalledNames())
    }

    /** The names that the newest voice session loaded with, which may still wait for a change (section 8.3). */
    internal val listeningNames = MutableStateFlow(CalledNames())

    // The word lists of [NameCheck]: read for a check or a lesson, and kept by neither, nor by the voice session.
    private suspend fun words(asset: String): Set<String> = withContext(Dispatchers.IO) {
        appContext.assets.open(asset).bufferedReader().useLines { it.toHashSet() }
    }

    // Kestrel learns with the keyword spotter's model and the recogniser's.
    private fun nameModels(): String = models.manifest.fingerprint(setOf(Engine.KWS, Engine.ASR))

    /** The lessons of the page "Teach Kestrel your voice" (sections 8.3 and 15). */
    internal val nameTeacher: NameTeaching by lazy {
        NameTeacher(
            scope = scope,
            store = nameStore,
            check = NameCheck(
                ordinaryWords = { words(ENGLISH_WORDS) },
                placeNames = { words(PLACE_NAMES) },
                contacts = { withContext(Dispatchers.IO) { contacts.contacts()?.flatMap { it.names } } },
                spells = voice::spells,
            ),
            ordinaryWords = { words(ENGLISH_WORDS) },
            models = { withContext(Dispatchers.IO) { nameModels() } },
            lend = listening::lend,
            reopen = listening::reopen,
            open = {
                NameEngines.open(voice) {
                    BoostWordBudget.combine(boostWordSource(nameStore.names.current(reportFailure)).words(), emptyList(), CommandVocabulary.BOOST)
                }
            },
            microphone = { listening.microphones() },
            releasing = { block -> engineMemory.releasing(block) },
            report = reportFailure,
        )
    }

    /** The comparison of the ways to hear the owner over the phone's sound (section 8.11), with the check of the name. */
    internal val soundComparison: SoundComparing by lazy { SoundComparison(scope, nameTeacher, overSound::tryOut, overSound.overMedia.now) }

    /** Lets a new choice of the voice count by itself (sections 8.2 and 8.3). */
    internal val voiceRenewal: SessionRenewal by lazy { SessionRenewal(scope, listening::reopen) }

    /**
     * The launcher's apps that "open X" chooses from (design spec, section 9.5): one list for the routing of the instant
     * commands, which Listening's Orchestrator reads, and for the command itself, read again while Kestrel is on after
     * each change of the packages, the work profile or the language.
     */
    internal val launcherCatalog: LauncherCatalog by lazy { LauncherCatalog(appContext, scope, reportFailure) }

    // The Orchestrator decides with the newest list whether an "open" phrase is an instant command (section 9.5). The
    // catalogue watches the phone's changes only while Kestrel is on, when the instant commands can run.
    private fun followApps(listening: Listening) {
        scope.launch { listening.kestrelOn.collect { on -> launcherCatalog.watch(on) } }
        scope.launch { launcherCatalog.installed.filterNotNull().collect { listening.send(Event.Apps(it)) } }
    }

    // Section 22.7.2: what can end a standing "Ask Kestrel?" offer reaches the Orchestrator, whose rules alone decide: every
    // settled screen (what has the focus and the app in front), which the rules read only while an offer stands, the
    // agent-free list from the settings, and whether another app plays media or game audio while Kestrel is on. The
    // screen session reports a settled screen only while it follows the screen, which keepScreenFresh asks for while
    // Kestrel listens with the screen on, the only time an offer can stand; an acceptance reads the focus again itself.
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun followOffers(listening: Listening) {
        scope.launch {
            screen.flatMapLatest { it?.settled ?: emptyFlow() }.collect { listening.send(Event.ScreenSettled) }
        }
        scope.launch {
            settings.observe(SettingKeys.AGENT_FREE_APPS)
                .catch { error -> if (error is Exception) reportFailure("Reading the agent-free apps", error) else throw error }
                .collect { changes -> listening.send(Event.AgentFree(AgentFreeApps.from(changes))) }
        }
        val otherAudio = OtherAudioWatch(appContext.getSystemService(AudioManager::class.java)) { playing ->
            listening.send(Event.OtherAudio(playing))
        }
        scope.launch { listening.kestrelOn.collect(otherAudio::watch) }
    }

    /**
     * The phone's screen, lock and calls (design 5.5 and 6.5 of sub-project 7): one receiver and one call listener for
     * ListeningService, Listening and, from plan 7D's switch-over, the conversation.
     */
    internal val phoneSignals: PhoneSignals by lazy {
        // How long the keyguard took to read unlocked after USER_PRESENT: a count only, which Task 14 measures.
        val screens = AndroidScreenSource(appContext) { millis -> Log.i(TAG, "the keyguard caught up $millis ms after USER_PRESENT") }
        PhoneSignals(screens, AndroidCallMonitor(appContext))
    }

    /** The screen's turn (spec 7.3; design 7.1 of sub-project 7): the instant commands, the settings and the goals wait in it. */
    internal val screenTurns: ScreenTurns by lazy { ScreenTurns(reportFailure) }

    /**
     * The native memory of Kestrel's closed speech engines (design spec, section 8.5): after each end of a voice
     * session's engines, each unload of Kestrel's own voice and each "Try it" with a voice of the page's own, the
     * allocator returns their memory to the system through Kestrel's own native library, off the callers' threads. The
     * debug hook voice-memory reads it and switches its purge after each close for the process.
     */
    internal val engineMemory: EngineMemory by lazy { EngineMemory(NativeMemory::purge, Dispatchers.IO, reportFailure) }

    /** The microphone of the newest voice session, for the debug hook voice-route (plan 2E). */
    @Volatile
    internal var latestMicrophone: MicCapture? = null
        private set

    private val screens = MutableStateFlow<ScreenSession?>(null)

    /** Kestrel's screen layer while its accessibility service is connected, otherwise null. */
    val screen: StateFlow<ScreenSession?> = screens.asStateFlow()

    /** The labels on the screen as boost words (section 8.3). */
    private val screenLabels = ScreenBoostWords { screen.value }

    /**
     * While a voice session is open and Kestrel listens with the screen on and the phone unlocked, the screen session
     * builds a snapshot after each settled change of the screen, so that each utterance's boost words read a current one
     * without waiting (section 8.3). A screen session that connects while Kestrel listens is kept fresh too. When the mode
     * leaves Listening, for a pause, a call or off, the numbers, the "Which one?" numbers, the labels and the grid go,
     * because only voice removes them and no command works then (section 9.4); a screen that turns off leaves them, as
     * they come back with it.
     */
    private fun keepScreenFresh(listening: Listening) {
        scope.launch {
            combine(screens, listening.state, listening.sessionPhase) { session, state, phase ->
                session to (phase.listens && state.mode == Mode.LISTENING && state.screenOn)
            }.collect { (session, fresh) -> session?.keepFresh = fresh }
        }
        scope.launch {
            listening.state.map { it.mode }.distinctUntilChanged().collect { mode ->
                // One task per change, as the bar's, so that a failure ends only that call.
                if (mode != Mode.LISTENING) screens.value?.let { session -> scope.launch { session.hideOverlays() } }
            }
        }
    }

    // Built at the first "Kestrel, open settings", after every part of the graph that it uses.
    private val settingsOpener by lazy {
        SettingsOpener(
            timeline,
            serviceOn = { screen.value != null },
            roleHeld = { appContext.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) },
            startActivity = { appContext.startActivity(MainActivity.freshIntent(appContext)) },
            showSession = { KestrelAssistantService.openSettings() },
            offer = { problems.offerSettings() },
            report = reportFailure,
        )
    }

    /**
     * When Kestrel was installed or last updated: a measure of Kokoro's speed belongs to one install (plan 2E). Its first
     * read is a binder call, so the callers read it on Dispatchers.IO, never on the main thread or Listening's thread.
     */
    internal val installedAt: Long by lazy {
        appContext.packageManager
            .getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(0))
            .lastUpdateTime
    }

    /**
     * Whether this phone's stored measure says that Kokoro is too slow, so that Piper speaks without loading Kokoro. It
     * reads [installedAt] on Dispatchers.IO.
     */
    private suspend fun kokoroKnownTooSlow(): Boolean {
        val installed = withContext(Dispatchers.IO) { installedAt }
        return settings.get(SettingKeys.KOKORO_SPEED).tooSlow(voice.kokoroModel, installed) != null
    }

    /**
     * Whether Kokoro speaks more slowly than real time on this phone (design spec, sections 5.3 and 8.2): measured once for
     * each Kokoro model and install of Kestrel, when Kokoro first loads for a voice session, and stored. The measure
     * synthesizes a short sentence and then one of about 5 s, which takes about 10 s on the A71 with the fp32 model, so
     * that session's voice comes that much later once; the session listens meanwhile, and the measure starts only after
     * the recogniser's load (section 8.5). It reads [installedAt] on Dispatchers.IO and measures on Dispatchers.Default,
     * because the measure is CPU work. It runs in the voice's background load, so the session's close cancels it, and
     * loadChosenVoice then closes Kokoro.
     */
    private suspend fun kokoroTooSlow(kokoro: Synthesizer): Boolean {
        val installed = withContext(Dispatchers.IO) { installedAt }
        return measuredTooSlow(
            kokoro,
            voice.kokoroModel,
            installed,
            stored = { settings.get(SettingKeys.KOKORO_SPEED) },
            store = { settings.set(SettingKeys.KOKORO_SPEED, it) },
            report = reportFailure,
        ) { withContext(Dispatchers.Default) { realTimeFactor(it, SystemClock::elapsedRealtime) } }
    }

    internal fun attachScreen(session: ScreenSession) {
        // Design D19 of sub-project 5: the stored branch of this device; until it is read, the session's default counts.
        scope.launch { session.touchSource = settings.get(SettingKeys.TOUCH_SOURCE) }
        screens.value = session
    }

    internal fun detachScreen(session: ScreenSession) {
        screens.compareAndSet(session, null)
    }

    private companion object {
        const val TAG = "Kestrel"

        // SCOWL's small English word list (THIRD_PARTY_NOTICES.md), one word to a line, in small letters.
        const val ENGLISH_WORDS = "english-words.txt"

        // The places of GeoNames whose name is one word, as NameCheck compares names (THIRD_PARTY_NOTICES.md).
        const val PLACE_NAMES = "place-names.txt"
    }
}
