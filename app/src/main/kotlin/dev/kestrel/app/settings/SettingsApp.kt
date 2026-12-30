package dev.kestrel.app.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.app.listen.VoiceOptionsSetting
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.safety.Mode
import dev.kestrel.safety.SafetySettings
import dev.kestrel.voice.VoiceChoice

/** The pages of the settings app (design spec, section 15). Later sub-projects add their own pages. */
enum class SettingsPage { HOME, CHECKLIST, LISTENING, VOICE, COMMANDS, SAFETY, ACTIVITY_LOG, NETWORK_LOG, ABOUT, PROVIDERS, CONVERSATIONS, ADVANCED, NETWORK_ACCESS, FILES, NAME, OVER_MUSIC }

/** The pages that show how the model files stand: the voice page offers Kokoro, and the name page its lesson, only with them. */
private val MODEL_PAGES = setOf(SettingsPage.CHECKLIST, SettingsPage.ABOUT, SettingsPage.VOICE, SettingsPage.NAME)

/**
 * A request to show [page], from an intent that opened the settings app, such as "What can I say?" (design spec, section
 * 15). Not a data class: two requests for the same page are different requests, so the second one still switches to the
 * page after the owner has left it. [resumeAdd] says that the request is the return from a sign-in in the browser (design
 * D10 of sub-project 4); the Providers page keeps its add flow by itself, because its sub-page is its own saved state.
 */
class PageRequest(val page: SettingsPage, val resumeAdd: Boolean = false)

/**
 * What a control of a settings page asks the activity to do, such as the button of a checklist step. EARBUDS_PERMISSION is
 * the button of the earbuds' hint, and EARBUDS_PERMISSION_ONCE the switch above it, which asks no second time (spec 8.4).
 */
enum class SetupAction {
    ACCESSIBILITY_SETTINGS,
    PERMISSIONS,
    APP_SETTINGS,
    CALL_PERMISSIONS,
    DEFAULT_APPS,
    NOTIFICATION_ACCESS,
    CHOOSE_FOLDER,
    EARBUDS_PERMISSION,
    EARBUDS_PERMISSION_ONCE,
    ALL_FILES_ACCESS,
    INSTALLER_ACCESS,
    CUSTOMIZATIONS,
    MEDIA_SOUND,
}

/**
 * Kestrel's settings app. Every page has a Back button, because a voice user cannot easily use the back gesture.
 * [onCheckModels] checks the model files again, which happens whenever the checklist, the About page or the voice page
 * opens, and when the About page shows again after a licence text (design spec, 8.10). [request] names a page to show,
 * at the start and whenever a new request arrives. [onExportLogs] asks the owner for a file to export both logs to,
 * and [onConversation] opens the conversation of one of the activity log's tasks.
 */
@Composable
fun SettingsApp(
    status: SetupStatus,
    data: SettingsData,
    onAction: (SetupAction) -> Unit,
    onCheckModels: () -> Unit,
    request: PageRequest? = null,
    onConversation: (ConversationId) -> Unit = {},
    onExportLogs: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(request?.page ?: SettingsPage.HOME) }
    // A licence text, or what Kestrel tells the model, opens on top of the About page, and Back returns there.
    var licence by rememberSaveable { mutableStateOf<Licence?>(null) }
    var briefing by rememberSaveable { mutableStateOf(false) }
    // A new request, such as a second "What can I say?" while the app shows another page, switches to its page.
    LaunchedEffect(request) {
        request?.let {
            // Leaving the Providers page this way leaves its add flow too, whose sub-page goes with the page (design D10).
            if (page == SettingsPage.PROVIDERS && it.page != SettingsPage.PROVIDERS) data.providers?.leaveAddFlow()
            page = it.page
            licence = null
            briefing = false
        }
    }
    // Keyed on the licence too, so that the About page checks again when the owner comes back from a licence text.
    LaunchedEffect(page, licence, briefing) {
        if (licence == null && !briefing && (page == SettingsPage.CHECKLIST || page in MODEL_PAGES)) {
            onCheckModels()
        }
    }
    BackHandler(enabled = page != SettingsPage.HOME) {
        when {
            licence != null -> licence = null
            briefing -> briefing = false
            else -> page = SettingsPage.HOME
        }
    }
    // The checklist's provider step reads the stored profiles, which SetupStatusReader does not know.
    val providerReady by data.providerReady.collectAsState(initial = false)
    // Design D26 of sub-project 5: the flag is stored encrypted, and the Safety page sets it.
    val agentFreeReviewed by data.agentFreeReviewed.collectAsState(initial = false)
    // Spec 22.4.1: the folder's step is done once the owner chose Kestrel's folder.
    val folderChosen by data.folderChosen.collectAsState(initial = false)
    // Release plan: the model step waits for Kokoro's files when the owner chose Kokoro for the download.
    val downloadChoice by data.downloadChoice.collectAsState(initial = null)
    val nameTaught by data.nameTaught.collectAsState(initial = false)
    val states = SetupChecklist.states(SetupState.stored(status, providerReady, agentFreeReviewed, downloadChoice, folderChosen, nameTaught))
    val home = { page = SettingsPage.HOME }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        when (page) {
            SettingsPage.HOME -> ScrollingPage { HomePage(states, status, data, onAction) { page = it } }
            SettingsPage.CHECKLIST -> ScrollingPage {
                ChecklistPage(
                    states,
                    status.models,
                    status.samsung,
                    data,
                    onAction,
                    onCheckModels,
                    { page = SettingsPage.PROVIDERS },
                    { page = SettingsPage.SAFETY },
                    { page = SettingsPage.NAME },
                    home,
                )
            }
            SettingsPage.PROVIDERS -> ScrollingPage {
                val providers = data.providers
                if (providers != null) ProvidersPage(providers, home) else PageHeader(stringResource(R.string.providers_title), home)
            }
            SettingsPage.LISTENING -> ScrollingPage { ListeningPage(data, status, onAction, home) }
            SettingsPage.VOICE -> ScrollingPage { VoicePage(data, status, onAction, home) }
            SettingsPage.NAME -> ScrollingPage {
                val teaching = data.nameTeaching
                if (teaching != null) {
                    NamePage(teaching, data, status, onAction, { page = SettingsPage.OVER_MUSIC }, home)
                } else {
                    PageHeader(stringResource(R.string.settings_name), home)
                }
            }
            SettingsPage.OVER_MUSIC -> ScrollingPage { OverMusicPage(data, onAction, home) }
            SettingsPage.COMMANDS -> ScrollingPage { CommandsPage(data, home) }
            SettingsPage.SAFETY -> ScrollingPage { SafetyPage(data, home) }
            SettingsPage.CONVERSATIONS -> ScrollingPage { ConversationsPage(data, home) }
            SettingsPage.ADVANCED -> ScrollingPage { AdvancedPage(data, home) }
            SettingsPage.NETWORK_ACCESS -> ScrollingPage { NetworkAccessPage(data, home) }
            SettingsPage.FILES -> ScrollingPage { FilesPage(status, onAction, home) }
            SettingsPage.ACTIVITY_LOG -> ActivityLogPage(data, onExportLogs, onConversation, home)
            SettingsPage.NETWORK_LOG -> NetworkLogPage(data, onExportLogs, home)
            SettingsPage.ABOUT -> when (val shown = licence) {
                null -> if (briefing) {
                    ModelBriefingPage(data, status.allFiles) { briefing = false }
                } else {
                    ScrollingPage { AboutPage(data, status, onAction, { briefing = true }, { licence = it }, home) }
                }
                else -> LicencePage(shown, data) { licence = null }
            }
        }
    }
}

/** A page that scrolls as a whole. The log pages scroll their lists themselves. */
@Composable
private fun ScrollingPage(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), content = content)
}

/** The home page (spec 15): the setup first, and then the pages in groups, what the owner uses most in each group first. */
@Composable
internal fun HomePage(
    states: Map<SetupStep, StepState>,
    status: SetupStatus,
    data: SettingsData,
    onAction: (SetupAction) -> Unit,
    onOpen: (SettingsPage) -> Unit,
) {
    val done = states.values.count { it == StepState.DONE }
    val safety by data.safety.collectAsState(initial = null)
    val voice by data.voiceOptions.collectAsState(initial = null)
    val network by data.networkAccess.collectAsState(initial = null)
    val logsSummary = stringResource(R.string.settings_logs_summary)
    Text(stringResource(R.string.settings_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
    PageEntry(
        stringResource(R.string.settings_checklist),
        pluralStringResource(R.plurals.settings_checklist_progress, states.size, done, states.size),
    ) { onOpen(SettingsPage.CHECKLIST) }
    GroupTitle(R.string.settings_group_talking)
    PageEntry(stringResource(R.string.settings_listening), stringResource(R.string.settings_listening_summary)) {
        onOpen(SettingsPage.LISTENING)
    }
    PageEntry(stringResource(R.string.settings_voice), voiceSummary(voice)) { onOpen(SettingsPage.VOICE) }
    data.nameTeaching?.let { NameEntry(it) { onOpen(SettingsPage.NAME) } }
    OverMusicEntry(data) { onOpen(SettingsPage.OVER_MUSIC) }
    PageEntry(stringResource(R.string.settings_conversations), stringResource(R.string.settings_conversations_summary)) {
        onOpen(SettingsPage.CONVERSATIONS)
    }
    PageEntry(stringResource(R.string.settings_commands), stringResource(R.string.settings_commands_summary)) {
        onOpen(SettingsPage.COMMANDS)
    }
    GroupTitle(R.string.settings_group_ai)
    PageEntry(stringResource(R.string.providers_title), stringResource(R.string.providers_summary)) {
        onOpen(SettingsPage.PROVIDERS)
    }
    PageEntry(stringResource(R.string.customizations_title), stringResource(R.string.settings_customizations_summary)) {
        onAction(SetupAction.CUSTOMIZATIONS)
    }
    GroupTitle(R.string.settings_group_safety)
    PageEntry(stringResource(R.string.settings_safety), safetySummary(safety)) { onOpen(SettingsPage.SAFETY) }
    PageEntry(stringResource(R.string.settings_network_access), network?.let { stringResource(networkTitle(it)) }.orEmpty()) {
        onOpen(SettingsPage.NETWORK_ACCESS)
    }
    PageEntry(stringResource(R.string.settings_files), stringResource(if (status.allFiles) R.string.files_on else R.string.files_off)) {
        onOpen(SettingsPage.FILES)
    }
    PageEntry(stringResource(R.string.settings_activity_log), logsSummary) { onOpen(SettingsPage.ACTIVITY_LOG) }
    PageEntry(stringResource(R.string.settings_network_log), logsSummary) { onOpen(SettingsPage.NETWORK_LOG) }
    PageEntry(stringResource(R.string.settings_advanced), stringResource(R.string.settings_advanced_summary)) { onOpen(SettingsPage.ADVANCED) }
    GroupTitle(R.string.settings_group_about)
    PageEntry(stringResource(R.string.settings_about), stringResource(R.string.settings_about_summary, data.version)) {
        onOpen(SettingsPage.ABOUT)
    }
}

// Quieter than the entries' own titles, so that a group reads as their frame.
@Composable
private fun GroupTitle(@StringRes title: Int) = Text(
    stringResource(title),
    Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() },
    color = MaterialTheme.colorScheme.primary,
    style = MaterialTheme.typography.titleSmall,
)

@Composable
private fun voiceSummary(options: VoiceOptionsSetting?): String {
    if (options == null) return ""
    val name = stringResource(if (options.voice == VoiceChoice.KOKORO) R.string.voice_kokoro_short else R.string.voice_piper_short)
    return stringResource(R.string.settings_voice_summary, name, speedText(options.options().speed))
}

@Composable
private fun safetySummary(safety: SafetySettings?): String {
    if (safety == null) return ""
    val mode = stringResource(ModeChoice.of(safety.mode).title)
    return stringResource(if (safety.testMode) R.string.settings_test_mode_on else R.string.settings_test_mode_off, mode)
}

@Composable
internal fun PageEntry(title: String, summary: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The Back button and the title at the top of every page except the home page. */
@Composable
internal fun PageHeader(title: String, onBack: () -> Unit) {
    Column {
        TextButton(onClick = onBack) { Text(stringResource(R.string.settings_back)) }
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
    }
}

/** The title of a section of a page, a heading for TalkBack. */
@Composable
internal fun SectionTitle(title: String) =
    Text(title, Modifier.padding(top = 16.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
