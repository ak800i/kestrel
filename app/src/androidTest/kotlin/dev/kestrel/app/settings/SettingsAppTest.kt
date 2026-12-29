package dev.kestrel.app.settings

import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.kestrel.agent.goal.CreditLimit
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.app.R
import dev.kestrel.app.commands.CommandOptions
import dev.kestrel.app.download.DownloadChoice
import dev.kestrel.app.download.DownloadState
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.app.listen.VoiceOptionsSetting
import dev.kestrel.app.orchestrator.WakeUpMode
import dev.kestrel.app.providers.SignInState
import dev.kestrel.commands.CommandHelp
import dev.kestrel.conversation.engine.AllPastDeletion
import dev.kestrel.conversation.engine.HistoryDeletion
import dev.kestrel.conversation.engine.PastDeletion
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogEntry
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import dev.kestrel.safety.AgentFreeChanges
import dev.kestrel.safety.Mode
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.overlay.NumbersMode
import dev.kestrel.voice.VoiceChoice
import dev.kestrel.voice.models.DownloadFailure
import dev.kestrel.voice.models.Engine
import dev.kestrel.voice.models.Model
import dev.kestrel.voice.models.ModelFile
import dev.kestrel.voice.models.ModelStatus
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsAppTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val actions = mutableListOf<SetupAction>()
    private val data = FakeSettingsData()
    private var exports = 0
    private var checks = 0

    private fun show(status: SetupStatus) {
        compose.setContent { MaterialTheme { SettingsApp(status, data, { actions += it }, { checks++ }) { exports++ } } }
    }

    private fun text(@StringRes id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    /** A switch that is on when [on], else off. */
    private fun toggled(on: Boolean) = if (on) isOn() else isOff()

    private fun progress(done: Int): String =
        compose.activity.resources.getQuantityString(R.plurals.settings_checklist_progress, SetupStep.entries.size, done, SetupStep.entries.size)

    private fun openChecklist() {
        compose.onNodeWithText(text(R.string.settings_checklist)).performClick()
        compose.onNodeWithText(text(R.string.setup_service_title), substring = true).assertExists()
    }

    @Test
    fun theHomePageCountsTheStepsDone() {
        show(NOTHING_SET_UP.copy(serviceOn = true))

        // The service, Voice Access being off, and Kestrel's folder, which the fake data has chosen.
        compose.onNodeWithText(progress(3)).assertIsDisplayed()
    }

    // D56: the page shows what Android says of each access, and only its buttons open Android's pages.
    @Test
    fun theFilesPageShowsAndroidsAccessesAndOpensItsPages() {
        show(NOTHING_SET_UP.copy(allFiles = true))
        compose.onNodeWithText(text(R.string.settings_files)).performScrollTo().performClick()

        compose.onNodeWithText("${text(R.string.files_on)}: ${text(R.string.files_all_on_detail)}").assertExists()
        compose.onNodeWithText("${text(R.string.files_off)}: ${text(R.string.files_installer_detail)}").assertExists()
        assertEquals(emptyList<SetupAction>(), actions)
        compose.onNodeWithText(text(R.string.files_all_open)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.files_installer_open)).performScrollTo().performClick()

        assertEquals(listOf(SetupAction.ALL_FILES_ACCESS, SetupAction.INSTALLER_ACCESS), actions)
    }

    @Test
    fun stepsToDoOfferTheirActions() {
        show(NOTHING_SET_UP)
        openChecklist()
        compose.onNodeWithText(text(R.string.setup_battery_detail)).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.setup_battery_detail_samsung)).assertCountEquals(0)

        compose.onNodeWithText(text(R.string.setup_allow)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.setup_open_app_settings)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.setup_open_accessibility)).performScrollTo().performClick()

        assertEquals(
            listOf(SetupAction.PERMISSIONS, SetupAction.APP_SETTINGS, SetupAction.ACCESSIBILITY_SETTINGS),
            actions,
        )
    }

    @Test
    fun doneStepsOfferNoAction() {
        show(EVERYTHING_SET_UP)
        openChecklist()

        val labels = listOf(
            R.string.setup_allow,
            R.string.setup_open_app_settings,
            R.string.setup_open_accessibility,
            R.string.setup_allow_calls,
        )
        for (label in labels) {
            compose.onAllNodesWithText(text(label)).assertCountEquals(0)
        }
    }

    @Test
    fun voiceAccessBesideKestrelShowsTheWarning() {
        show(EVERYTHING_SET_UP.copy(voiceAccessOn = true))
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_voice_access_warning)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.setup_open_accessibility)).performScrollTo().performClick()
        assertEquals(listOf(SetupAction.ACCESSIBILITY_SETTINGS), actions)
    }

    @Test
    fun stepsThatNeedAttentionSayWhy() {
        // On a Samsung, the battery step's warning keeps "Never sleeping apps".
        show(NOTHING_SET_UP.copy(serviceEnabled = true, batteryRestricted = true, samsung = true))
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_service_warning)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.setup_battery_warning)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.setup_battery_never_sleeping)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theBatteryStepNamesNeverSleepingAppsOnlyOnASamsung() {
        show(NOTHING_SET_UP.copy(samsung = true))
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_battery_detail_samsung)).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.setup_battery_detail)).assertCountEquals(0)
    }

    @Test
    fun theBackButtonAndAndroidsBackReturnHome() {
        show(NOTHING_SET_UP)
        val progress = progress(2)

        openChecklist()
        compose.onNodeWithText(text(R.string.settings_back)).performClick()
        compose.onNodeWithText(progress).assertIsDisplayed()

        openChecklist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText(progress).assertIsDisplayed()
    }

    @Test
    fun theSafetyPageSwitchesTestMode() {
        show(NOTHING_SET_UP)
        compose.onNodeWithText(text(R.string.settings_test_mode_on, text(R.string.safety_mode_standard))).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.settings_safety)).performClick()

        compose.onNodeWithText(text(R.string.safety_test_mode)).assertIsOn().performClick()

        compose.onNodeWithText(text(R.string.safety_test_mode)).assertIsOff()
        assertFalse(data.testMode.value)
    }

    // Plan 6C: the Advanced page switches "Mark untrusted text" and says what it does. While the owner has made no choice,
    // the switch shows Kestrel's default, and the first tap stores his choice.
    @Test
    fun theAdvancedPageSwitchesMarkUntrustedTextAndSaysWhatItDoes() {
        data.advanced.value = AdvancedSettings()
        show(NOTHING_SET_UP)
        openFromHome(R.string.settings_advanced)

        compose.onNodeWithText(text(R.string.advanced_datamarking_detail)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.advanced_datamarking)).assert(toggled(AdvancedSettings.DATAMARKING_DEFAULT)).performClick()

        compose.onNodeWithText(text(R.string.advanced_datamarking)).assert(toggled(!AdvancedSettings.DATAMARKING_DEFAULT))
        assertEquals(AdvancedSettings(datamarking = !AdvancedSettings.DATAMARKING_DEFAULT), data.advanced.value)
    }

    @Test
    fun theLogPagesShowTheirEntries() {
        data.activity = listOf(
            LogEntry(2, 2_000, ActivityEvent(ActivityKind.ACTION, "Tapped Send", taskId = "task-1")),
            LogEntry(1, 1_000, ActivityEvent(ActivityKind.NOTE, "Started")),
        )
        data.network = listOf(
            LogEntry(5, 5_000, NetworkEvent("POST", "api.example.com", "/v1/chat", 2_048, 512, 200, NetworkOutcome.COMPLETED, durationMillis = 350)),
            LogEntry(4, 4_000, NetworkEvent("POST", "api.example.com", "/v1/stream", null, null, outcome = NetworkOutcome.RUNNING)),
            LogEntry(3, 3_000, NetworkEvent("GET", "api.example.com", "/v1/models", null, null, outcome = NetworkOutcome.UNFINISHED)),
        )
        show(NOTHING_SET_UP)

        openFromHome(R.string.settings_activity_log)
        compose.onNodeWithText("Tapped Send").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.log_task, "task-1")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.log_kind_note)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.settings_back)).performClick()

        openFromHome(R.string.settings_network_log)
        compose.onNodeWithText("POST api.example.com/v1/chat").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.log_network_status, 200)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.log_outcome_completed)).assertIsDisplayed()
        val sizes = text(
            R.string.log_network_sizes_in,
            Formatter.formatShortFileSize(compose.activity, 2_048),
            Formatter.formatShortFileSize(compose.activity, 512),
            text(R.string.log_network_millis, 350L),
        )
        compose.onNodeWithText(sizes).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.log_outcome_running)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.log_outcome_unfinished)).assertIsDisplayed()
        // The running and the unfinished request were not measured, so only the completed one says what it sent.
        compose.onAllNodesWithText(sentPrefix(), substring = true).assertCountEquals(1)
        compose.onNodeWithText(text(R.string.logs_export)).performClick()
        assertEquals(1, exports)
    }

    // Design D14 of sub-project 6: the page reads the log again when it changes, so a request's card follows it to its end.
    @Test
    fun theNetworkPageFollowsARequestToItsEnd() {
        val running = NetworkEvent("POST", "api.example.com", "/v1/chat", null, null, outcome = NetworkOutcome.RUNNING)
        data.network = listOf(LogEntry(1, 1_000, running))
        show(NOTHING_SET_UP)
        openFromHome(R.string.settings_network_log)
        compose.onNodeWithText(text(R.string.log_outcome_running)).assertIsDisplayed()

        data.network = listOf(LogEntry(1, 1_000, running.copy(requestBytes = 2_048, responseBytes = 512, status = 200, outcome = NetworkOutcome.COMPLETED, durationMillis = 12_345)))
        data.logChanges.value++

        compose.waitUntil(5_000) { compose.onAllNodesWithText(text(R.string.log_outcome_completed)).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(text(R.string.log_outcome_running)).assertCountEquals(0)
        val sizes = text(
            R.string.log_network_sizes_in,
            Formatter.formatShortFileSize(compose.activity, 2_048),
            Formatter.formatShortFileSize(compose.activity, 512),
            text(R.string.log_network_seconds, 12L),
        )
        compose.onNodeWithText(sizes).assertIsDisplayed()
    }

    /** The start of the sizes line, before its first size. */
    private fun sentPrefix(): String = text(R.string.log_network_sizes, "\u0000", "").substringBefore("\u0000")

    @Test
    fun deleteHistoryAsksFirst() {
        data.activity = listOf(LogEntry(1, 1_000, ActivityEvent(ActivityKind.NOTE, "Started")))
        show(NOTHING_SET_UP)
        openFromHome(R.string.settings_activity_log)

        compose.onNodeWithText(text(R.string.logs_delete)).performClick()
        compose.onNodeWithText(text(R.string.logs_delete_cancel)).performClick()
        compose.onNodeWithText("Started").assertIsDisplayed()
        assertEquals(0, data.deletions)

        compose.onNodeWithText(text(R.string.logs_delete)).performClick()
        compose.onNodeWithText(text(R.string.logs_delete_question)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.logs_delete_confirm)).performClick()

        compose.onNodeWithText(text(R.string.logs_empty)).assertIsDisplayed()
        assertEquals(1, data.deletions)
    }

    @Test
    fun aDeletionThatKestrelLeftAloneSaysWhyAndKeepsTheEntries() {
        data.activity = listOf(LogEntry(1, 1_000, ActivityEvent(ActivityKind.NOTE, "Started")))
        data.deletion = HistoryDeletion.REFUSED
        show(NOTHING_SET_UP)
        openFromHome(R.string.settings_activity_log)

        compose.onNodeWithText(text(R.string.logs_delete)).performClick()
        compose.onNodeWithText(text(R.string.logs_delete_confirm)).performClick()

        compose.onNodeWithText(text(R.string.logs_delete_refused)).assertIsDisplayed()
        compose.onNodeWithText("Started").assertIsDisplayed()
        assertEquals(1, data.deletions)
    }

    @Test
    fun theAboutPageShowsTheVersionAndOpensALicence() {
        show(NOTHING_SET_UP)
        compose.onNodeWithText(text(R.string.settings_about_summary, "9.9.9 (99)")).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.about_version, "9.9.9 (99)")).assertIsDisplayed()

        compose.onNodeWithText(text(R.string.about_licence_apache)).performScrollTo().performClick()

        compose.onNodeWithText("The first paragraph, wrapped.").assertIsDisplayed()
        assertEquals(listOf(Licence.APACHE), data.opened)
        compose.onNodeWithText(text(R.string.settings_back)).performClick()
        compose.onNodeWithText(text(R.string.about_version, "9.9.9 (99)")).assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText(progress(2)).assertIsDisplayed()
    }

    @Test
    fun theModelStepSaysWhileKestrelChecks() {
        show(NOTHING_SET_UP)
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_models_checking)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun bothPagesSayWhenTheModelCheckFailed() {
        show(NOTHING_SET_UP.copy(models = ModelCheck.Failed))
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_models_check_failed)).performScrollTo().assertIsDisplayed()

        compose.onNodeWithText(text(R.string.settings_back)).performClick()
        compose.onNodeWithText(text(R.string.settings_about_summary, "9.9.9 (99)")).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.about_models_check_failed)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theModelStepNamesTheFilesThatAreMissingOrDamaged() {
        val speech = ModelStatus(SPEECH, missing = listOf("asr/encoder.onnx"), damaged = listOf("asr/tokens.txt"))
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, speech))))
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_models_missing, "asr/encoder.onnx")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.setup_models_damaged, "asr/tokens.txt")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theAboutPageShowsEachModel() {
        val speech = ModelStatus(SPEECH, missing = listOf("asr/encoder.onnx", "asr/tokens.txt"), damaged = listOf("asr/joiner.onnx"))
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, speech))))
        compose.onNodeWithText(text(R.string.settings_about_summary, "9.9.9 (99)")).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.about_model_ready, "Voice (MIT)")).performScrollTo().assertIsDisplayed()
        val missing = compose.activity.resources.getQuantityString(R.plurals.about_model_missing, 2, "Speech (CC-BY-4.0)", 2)
        compose.onNodeWithText(missing).performScrollTo().assertIsDisplayed()
        val damaged = compose.activity.resources.getQuantityString(R.plurals.about_model_damaged, 1, "Speech (CC-BY-4.0)", 1)
        compose.onNodeWithText(damaged).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theChecklistAndTheAboutPageCheckTheModelsWhenTheyOpen() {
        show(NOTHING_SET_UP)
        compose.waitForIdle()
        assertEquals(0, checks)

        openChecklist()
        compose.waitForIdle()
        assertEquals(1, checks)

        compose.onNodeWithText(text(R.string.settings_back)).performClick()
        compose.onNodeWithText(progress(2)).assertIsDisplayed()
        assertEquals(1, checks)

        compose.onNodeWithText(text(R.string.settings_about_summary, "9.9.9 (99)")).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.about_version, "9.9.9 (99)")).assertIsDisplayed()
        assertEquals(2, checks)
    }

    @Test
    fun theAboutPageChecksTheModelsAgainAfterALicenceText() {
        show(NOTHING_SET_UP)
        compose.onNodeWithText(text(R.string.settings_about_summary, "9.9.9 (99)")).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.about_version, "9.9.9 (99)")).assertIsDisplayed()
        assertEquals(1, checks)

        compose.onNodeWithText(text(R.string.about_licence_apache)).performScrollTo().performClick()
        compose.onNodeWithText("The first paragraph, wrapped.").assertIsDisplayed()
        assertEquals(1, checks)

        compose.onNodeWithText(text(R.string.settings_back)).performClick()
        compose.onNodeWithText(text(R.string.about_version, "9.9.9 (99)")).assertIsDisplayed()
        assertEquals(2, checks)
    }

    @Test
    fun theCallStepAsksForThePhonePermissions() {
        show(NOTHING_SET_UP)
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_calls_detail)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.setup_allow_calls)).performScrollTo().performClick()

        assertEquals(listOf(SetupAction.CALL_PERMISSIONS), actions)
    }

    @Test
    fun theAssistantStepOpensTheDefaultApps() {
        show(NOTHING_SET_UP)
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_open_default_apps)).performScrollTo().performClick()

        assertEquals(listOf(SetupAction.DEFAULT_APPS), actions)
    }

    // Design 13 of sub-project 7: each choice counts at once.
    @Test
    fun theConversationsPageChangesTheTimesAndTheRetention() {
        show(NOTHING_SET_UP)
        openConversations()

        choice(ConversationsTags.QUIET, R.plurals.conversations_minutes, 1).assertIsSelected()
        choice(ConversationsTags.QUIET, R.plurals.conversations_minutes, 2).performScrollTo().performClick()
        choice(ConversationsTags.FOLLOW_UP, R.plurals.conversations_seconds, 20).performScrollTo().performClick()
        choice(ConversationsTags.RETENTION, R.plurals.conversations_days, 90).performScrollTo().performClick()

        choice(ConversationsTags.QUIET, R.plurals.conversations_minutes, 2).assertIsSelected()
        assertEquals(
            ConversationSettings(quietSeconds = 120, followUpSeconds = 20, retentionDays = 90),
            data.conversations.value,
        )
    }

    @Test
    fun theConversationsPageSetsARoundsLimitsAndItsCreditsOnlyForAProfileThatCountsThem() {
        show(NOTHING_SET_UP)
        openConversations()
        compose.onAllNodesWithText(text(R.string.conversations_credits_title)).assertCountEquals(0)

        compose.onNode(hasText(text(R.string.conversations_replies, "1,000")) and hasAnyAncestor(hasTestTag(ConversationsTags.REPLIES)))
            .performScrollTo().performClick()
        choice(ConversationsTags.MINUTES, R.plurals.conversations_hours, 2).performScrollTo().performClick()
        data.credits.value = true
        compose.onNode(hasText(text(R.string.conversations_credits, "2,500")) and hasAnyAncestor(hasTestTag(ConversationsTags.CREDITS)))
            .performScrollTo().performClick()

        compose.waitForIdle()
        assertEquals(GoalLimits(replies = 1_000, workMinutes = 120, credits = CreditLimit.Credits(2_500)), data.conversations.value.limits)
    }

    @Test
    fun deleteAllPastConversationsAsksFirst() {
        show(NOTHING_SET_UP)
        openConversations()

        compose.onNodeWithText(text(R.string.conversations_delete_all)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.conversations_delete_all_question)).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.conversations_cancel)) and hasAnyAncestor(isDialog())).performClick()
        assertEquals(0, data.pastDeletions)

        compose.onNodeWithText(text(R.string.conversations_delete_all)).performScrollTo().performClick()
        compose.onNode(hasText(text(R.string.conversations_delete_all_confirm)) and hasAnyAncestor(isDialog())).performClick()

        compose.onNodeWithText(text(R.string.conversations_deleted)).performScrollTo().assertIsDisplayed()
        assertEquals(1, data.pastDeletions)
    }

    // Review B-M4 of plan 7F: a deletion that runs shows when the owner opens the page again, and the page offers no second.
    @Test
    fun aDeletionThatRunsShowsWhenThePageOpensAgainAndOffersNoSecond() {
        data.allPastDeletion.value = AllPastDeletion.Running
        show(NOTHING_SET_UP)
        openConversations()

        compose.onNodeWithText(text(R.string.conversations_deleting)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversations_delete_all)).performScrollTo().assertIsNotEnabled()

        data.allPastDeletion.value = AllPastDeletion.Ended(PastDeletion.DELETED)
        compose.onNodeWithText(text(R.string.conversations_deleted)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversations_delete_all)).assertIsEnabled()
    }

    // Review B-N1 of plan 7F: the outcome of a deletion that the page did not see running is not shown or read out again.
    @Test
    fun anEarlierDeletionsOutcomeIsNotShownAgain() {
        data.allPastDeletion.value = AllPastDeletion.Ended(PastDeletion.DELETED)
        show(NOTHING_SET_UP)
        openConversations()

        compose.onNodeWithText(text(R.string.conversations_delete_all)).performScrollTo().assertIsEnabled()
        compose.onAllNodesWithText(text(R.string.conversations_deleted)).assertCountEquals(0)
    }

    private fun openConversations() {
        compose.onNodeWithText(text(R.string.settings_conversations)).performScrollTo().performClick()
    }

    // The choice labelled with plural [id] of [count] in the group with [tag]: the groups share labels such as "30 seconds".
    private fun choice(tag: String, id: Int, count: Int) =
        compose.onNode(hasText(compose.activity.resources.getQuantityString(id, count, count)) and hasAnyAncestor(hasTestTag(tag)))

    @Test
    fun theListeningPageChangesTheOptions() {
        show(NOTHING_SET_UP)
        compose.onNodeWithText(text(R.string.settings_listening)).performClick()

        compose.onNodeWithText(text(R.string.listening_wake_up_resume)).assertIsSelected()
        compose.onNodeWithText(text(R.string.listening_wake_up_stay_off)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.listening_pause_after_silence)).performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText(text(R.string.listening_call_commands)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.listening_earbud_microphone)).performScrollTo().performClick()
        // Design spec, section 22.7.2: the offer is on by default.
        compose.onNodeWithText(text(R.string.listening_offer_to_ask)).performScrollTo().assertIsOn().performClick()

        compose.onNodeWithText(text(R.string.listening_earbud_microphone)).assertIsOn()
        compose.onNodeWithText(text(R.string.listening_offer_to_ask)).assertIsOff()
        compose.onNodeWithText(text(R.string.listening_wake_up_stay_off)).assertIsSelected()
        assertEquals(
            ListeningOptions(WakeUpMode.STAY_OFF, pauseAfterSilence = true, callCommands = true, earbudMicrophone = true, offerToAsk = false),
            data.listening.value,
        )
    }

    @Test
    fun theListeningPageShowsTheWaysToStartKestrel() {
        show(NOTHING_SET_UP.copy(serviceOn = true, shortcutTarget = true))
        compose.onNodeWithText(text(R.string.settings_listening)).performClick()

        compose.onNodeWithText(text(R.string.listening_service_on)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.listening_shortcut_set)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.listening_button_not_set)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.listening_tile)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.listening_assistant_not_held)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.setup_open_default_apps)).performScrollTo().performClick()

        assertEquals(listOf(SetupAction.DEFAULT_APPS), actions)
    }

    @Test
    fun theCommandsPageChangesTheOptionsAndListsTheCommands() {
        show(NOTHING_SET_UP)
        compose.onNodeWithText(text(R.string.settings_commands)).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.commands_numbers_all)).assertIsSelected()
        compose.onNodeWithText(text(R.string.commands_require_verbs)).assertIsOff().performClick()
        compose.onNodeWithText(text(R.string.commands_numbers_unlabeled)).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.commands_require_verbs)).assertIsOn()
        compose.onNodeWithText(text(R.string.commands_numbers_unlabeled)).assertIsSelected()
        assertEquals(CommandOptions(requireVerbs = true, numbers = NumbersMode.UNLABELED), data.commandOptions.value)
        // The list that "What can I say?" opens: each group of commands with its examples.
        val group = CommandHelp.groups.first()
        compose.onAllNodesWithText(group.title).onFirst().performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(group.examples.first()).onFirst().performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aRequestedPageOpensAndTheSameRequestAgainSwitchesBackToIt() {
        var request by mutableStateOf<PageRequest?>(PageRequest(SettingsPage.COMMANDS))
        compose.setContent { MaterialTheme { SettingsApp(NOTHING_SET_UP, data, { actions += it }, { checks++ }, request) { exports++ } } }
        compose.onNodeWithText(text(R.string.commands_list)).assertExists()

        compose.onNodeWithText(text(R.string.settings_back)).performClick()
        compose.onNodeWithText(text(R.string.settings_checklist)).assertIsDisplayed()
        // A second "What can I say?" while the app shows another page.
        request = PageRequest(SettingsPage.COMMANDS)

        compose.onNodeWithText(text(R.string.commands_list)).assertExists()
    }

    private fun openVoicePage() {
        compose.onNodeWithText(text(R.string.settings_voice)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.voice_choice)).assertIsDisplayed()
    }

    @Test
    fun kokoroCanBeChosenWhenItsFilesAreReady() {
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, READY_KOKORO))))
        openVoicePage()
        // The page checks the models when it opens, so that it offers Kokoro only while its files are ready.
        compose.waitForIdle()
        assertEquals(1, checks)

        compose.onNodeWithText(text(R.string.voice_piper)).assertIsSelected()
        compose.onNodeWithText(text(R.string.voice_kokoro)).performClick()

        compose.onNodeWithText(text(R.string.voice_kokoro)).assertIsSelected()
        assertEquals(VoiceChoice.KOKORO, data.voiceOptions.value.voice)
        compose.onAllNodesWithText(text(R.string.voice_kokoro_missing)).assertCountEquals(0)
    }

    @Test
    fun kokoroCannotBeChosenWithoutItsFiles() {
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, ABSENT_KOKORO))))
        openVoicePage()

        compose.onNodeWithText(text(R.string.voice_kokoro)).assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.voice_kokoro_missing)).assertIsDisplayed()
        assertEquals(VoiceChoice.PIPER, data.voiceOptions.value.voice)
    }

    @Test
    fun theSpeedChangesInStepsAndStopsAtItsLimit() {
        show(NOTHING_SET_UP)
        openVoicePage()

        repeat(4) { compose.onNodeWithText(text(R.string.voice_faster)).performClick() }

        compose.onNodeWithText(text(R.string.voice_speed, "1.4")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.voice_faster)).assertIsNotEnabled()
        assertEquals(1.4f, data.voiceOptions.value.speed)
        compose.onNodeWithText(text(R.string.voice_slower)).performClick()
        compose.onNodeWithText(text(R.string.voice_speed, "1.3")).assertIsDisplayed()
    }

    @Test
    fun tryItSpeaksWithTheChoiceOnThePage() {
        data.voiceOptions.value = VoiceOptionsSetting(VoiceChoice.PIPER, speed = 1.2f)
        show(NOTHING_SET_UP)
        compose.onNodeWithText(text(R.string.settings_voice_summary, text(R.string.voice_piper_short), "1.2")).assertIsDisplayed()
        openVoicePage()

        compose.onNodeWithText(text(R.string.voice_try)).performScrollTo().performClick()

        compose.waitUntil(5_000) { data.tried.isNotEmpty() }
        assertEquals(listOf(VoiceOptionsSetting(VoiceChoice.PIPER, speed = 1.2f)), data.tried)
    }

    @Test
    fun aFailedTryGoesWhenTheChoiceChanges() {
        data.tryFailure = IllegalStateException("Android refused the audio")
        show(NOTHING_SET_UP)
        openVoicePage()

        val failed = text(R.string.voice_try_failed)
        compose.onNodeWithText(text(R.string.voice_try)).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.voice_faster)).performScrollTo().performClick()

        compose.onAllNodesWithText(failed).assertCountEquals(0)
    }

    @Test
    fun theVoicePageSaysWhenKokoroDidNotLoad() {
        data.voiceOptions.value = VoiceOptionsSetting(VoiceChoice.KOKORO)
        data.kokoroFailed.value = true
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, READY_KOKORO))))
        openVoicePage()

        compose.onNodeWithText(text(R.string.voice_kokoro_failed)).assertIsDisplayed()
        // With Piper chosen, the page has nothing to say about Kokoro.
        compose.onNodeWithText(text(R.string.voice_piper)).performClick()
        compose.onAllNodesWithText(text(R.string.voice_kokoro_failed)).assertCountEquals(0)
    }

    @Test
    fun theVoicePageSaysWhenKokoroIsTooSlowOnThePhone() {
        data.voiceOptions.value = VoiceOptionsSetting(VoiceChoice.KOKORO)
        data.kokoroSlow.value = 1.81f
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, READY_KOKORO))))
        openVoicePage()

        compose.onNodeWithText(text(R.string.voice_kokoro_slow, "1.81")).assertIsDisplayed()
        // While Kestrel listens with Piper, "Try it" does not load a second Kokoro.
        data.tryFailure = KokoroTooSlowException()
        compose.onNodeWithText(text(R.string.voice_try)).performClick()
        compose.onNodeWithText(text(R.string.voice_try_kokoro_off)).assertIsDisplayed()
        // With Piper chosen, the page has nothing to say about Kokoro's speed.
        compose.onNodeWithText(text(R.string.voice_piper)).performClick()
        compose.onAllNodesWithText(text(R.string.voice_kokoro_slow, "1.81")).assertCountEquals(0)
    }

    @Test
    fun theAboutPageSaysThatAnOptionalModelIsNotOnThePhone() {
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, ABSENT_KOKORO))))
        compose.onNodeWithText(text(R.string.settings_about_summary, "9.9.9 (99)")).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.about_model_absent, "Kokoro (Apache-2.0)")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theChecklistDoesNotNameTheFilesOfAnOptionalModelThatIsNotOnThePhone() {
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, ABSENT_KOKORO))))
        openChecklist()
        openModelStep()

        compose.onAllNodesWithText(text(R.string.setup_models_missing, "tts-kokoro/model.onnx")).assertCountEquals(0)
    }

    @Test
    fun aRequestForAnotherPageLeavesTheAddFlowAndForgetsItsSignIn() {
        val providers = FakeProviderData()
        data.providers = providers
        var request by mutableStateOf<PageRequest?>(PageRequest(SettingsPage.PROVIDERS))
        compose.setContent { MaterialTheme { SettingsApp(NOTHING_SET_UP, data, { actions += it }, { checks++ }, request) { exports++ } } }
        compose.onNodeWithText(text(R.string.providers_add)).performScrollTo().performClick()
        providers.signIn.value = SignInState.Waiting("xai", "xai-oauth")
        compose.waitForIdle()

        // "What can I say?" while the add flow's sign-in waits.
        request = PageRequest(SettingsPage.COMMANDS)

        compose.onNodeWithText(text(R.string.commands_list)).assertExists()
        assertEquals(SignInState.Idle, providers.signIn.value)
    }

    @Test
    fun theProviderStepOpensTheProvidersPage() {
        show(NOTHING_SET_UP)
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_provider_open)).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.providers_title)).assertIsDisplayed()
    }

    @Test
    fun theNotificationAccessStepOpensAndroidsPageAndSaysHowToAllowARestrictedSetting() {
        show(NOTHING_SET_UP)
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_notification_access_restricted)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.setup_open_notification_access)).performScrollTo().performClick()

        assertEquals(listOf(SetupAction.NOTIFICATION_ACCESS), actions)
    }

    @Test
    fun theAgentFreeStepOpensTheSafetyPageAndCountsOnceTheSuggestionsWereReviewed() {
        show(NOTHING_SET_UP)
        compose.onNodeWithText(progress(2)).assertIsDisplayed()
        data.agentFreeReviewed.value = true
        compose.onNodeWithText(progress(3)).assertIsDisplayed()
        data.agentFreeReviewed.value = false
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_open_agent_free)).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.safety_test_mode)).assertIsDisplayed()
    }

    private fun openFromHome(@StringRes title: Int) {
        compose.onNodeWithText(text(title)).performScrollTo().performClick()
    }

    @Test
    fun theSafetyPageStoresTheModeAndTestModesNames() {
        show(NOTHING_SET_UP)
        openFromHome(R.string.settings_safety)

        compose.onNodeWithText(text(R.string.safety_mode_relaxed)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.safety_whatsapp_name)).performScrollTo().performTextInput("Test Owner")
        compose.onNodeWithText(text(R.string.safety_owner_emails)).performScrollTo().performTextInput("owner@example.com")
        compose.waitForIdle()

        assertEquals(Mode.RELAXED, data.safety.value.mode)
        assertEquals("Test Owner", data.safety.value.whatsappOwnName)
        assertEquals(listOf("owner@example.com"), data.safety.value.ownerEmails)
        compose.onNodeWithText(text(R.string.safety_viber_unchecked)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aTickedSuggestionBecomesAgentFreeAndTheReviewIsStored() {
        data.apps = listOf(LauncherApp("Moja Banka", "rs.example.mojabanka", null), LauncherApp("Recipes", "org.example.recipes", null))
        show(NOTHING_SET_UP)
        openFromHome(R.string.settings_safety)

        compose.onNodeWithText(text(R.string.safety_suggestions)).performScrollTo().performClick()
        compose.onAllNodesWithText("Recipes").assertCountEquals(0)
        compose.onNodeWithText("Moja Banka").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.safety_add_ticked)).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(listOf("rs.example.mojabanka"), data.agentFree.value.added)
        assertEquals(true, data.agentFreeReviewed.value)
        compose.onNodeWithText("Moja Banka").performScrollTo().assertIsDisplayed()
    }

    // Plan 8F: the settings' Memory page is gone, so the home page has no entry for it, and "Delete history" asks about the
    // names of the contacts that recent tasks found, which it deletes with the logs and the past conversations.
    @Test
    fun theHomePageHasNoMemoryEntryAndDeleteHistoryNamesTheFoundContacts() {
        data.activity = listOf(LogEntry(1, 1_000, ActivityEvent(ActivityKind.NOTE, "Started")))
        show(NOTHING_SET_UP)
        compose.onNodeWithText(text(R.string.settings_activity_log)).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Memory").assertCountEquals(0)

        openFromHome(R.string.settings_activity_log)
        compose.onNodeWithText(text(R.string.logs_delete)).performClick()

        val question = text(R.string.logs_delete_question)
        assertTrue(question, "the names of contacts that recent tasks found" in question)
        compose.onNodeWithText(question).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.logs_delete_cancel)).performClick()
        assertEquals(0, data.deletions)
    }

    @Test
    fun twoQuickAgentFreeAddsAreBothKept() {
        data.apps = listOf(LauncherApp("Moja Banka", "rs.example.mojabanka", null), LauncherApp("Recipes", "org.example.recipes", null))
        // The encrypted store shows a change only later, so the page still lists the first app when the second tap comes.
        data.agentFreeLate = true
        show(NOTHING_SET_UP)
        openFromHome(R.string.settings_safety)

        compose.onNodeWithText(text(R.string.safety_add_app)).performScrollTo().performClick()
        compose.onNodeWithText("Moja Banka").performScrollTo().performClick()
        compose.onNodeWithText("Recipes").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(setOf("rs.example.mojabanka", "org.example.recipes"), data.storedAgentFree.added.toSet())
    }

    @Test
    fun theSafetyPageListsTheScreenshotApprovalsAndRevokesOne() {
        val approval = dev.kestrel.app.agent.eyes.ScreenshotApproval("com.example.maps", "github-copilot")
        data.approvals.value = listOf(dev.kestrel.app.agent.eyes.ScreenshotApprovalRow(approval, "Maps", "GitHub Copilot"))
        show(NOTHING_SET_UP)
        compose.onNodeWithText(text(R.string.settings_safety)).performClick()
        compose.onNodeWithText(text(R.string.safety_screenshots_row, "Maps", "GitHub Copilot")).performScrollTo().assertIsDisplayed()

        compose.onNodeWithText(text(R.string.safety_screenshots_revoke)).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.safety_screenshots_none)).performScrollTo().assertIsDisplayed()
        assertEquals(0, data.approvals.value.size)
    }

    @Test
    fun theModelStepOffersTheSuggestedVoiceAndDownloadsTheChoice() {
        data.choice.value = DownloadChoice(VoiceChoice.KOKORO, VoiceChoice.KOKORO, mobileData = false)
        show(NOTHING_SET_UP)
        openChecklist()
        compose.onNodeWithText(text(R.string.setup_models_suggest_kokoro)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.voice_kokoro)).performScrollTo().assertIsSelected()

        compose.onNodeWithText(text(R.string.voice_piper)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.setup_models_mobile_data)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.setup_models_download)).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(listOf(DownloadChoice(VoiceChoice.PIPER, VoiceChoice.KOKORO, mobileData = true)), data.downloads)
    }

    @Test
    fun theModelStepShowsTheProgressAndCancels() {
        data.download.value = DownloadState.Running(doneBytes = 100_000_000, totalBytes = 400_000_000)
        show(NOTHING_SET_UP)
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_models_progress, 100L, 400L)).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.setup_models_download)).assertCountEquals(0)
        compose.onNodeWithText(text(R.string.setup_models_cancel)).performScrollTo().performClick()

        assertEquals(1, data.cancels)
    }

    @Test
    fun theModelStepSaysWhyADownloadStoppedAndChecksTheModelsWhenOneEnds() {
        data.download.value = DownloadState.Failed(DownloadFailure.MeteredNetwork())
        show(NOTHING_SET_UP)
        openChecklist()
        compose.onNodeWithText(text(R.string.setup_models_metered)).performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        val before = checks

        data.download.value = DownloadState.Done
        compose.waitForIdle()

        assertEquals(before + 1, checks)
    }

    // A done step is one line, which a tap opens.
    private fun openModelStep() = compose.onNodeWithText("✓ " + text(R.string.setup_models_title)).performScrollTo().performClick()

    @Test
    fun aVoiceChosenInTheDoneModelStepCountsAtOnceWhenItsFilesAreThere() {
        data.choice.value = DownloadChoice(VoiceChoice.KOKORO, VoiceChoice.KOKORO, mobileData = false)
        data.voiceOptions.value = VoiceOptionsSetting(voice = VoiceChoice.KOKORO)
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, READY_KOKORO))))
        openChecklist()
        openModelStep()

        compose.onNodeWithText(text(R.string.voice_piper)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(VoiceChoice.PIPER, data.voiceOptions.value.voice)

        compose.onNodeWithText(text(R.string.voice_kokoro)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(VoiceChoice.KOKORO, data.voiceOptions.value.voice)
        compose.onAllNodesWithText(text(R.string.setup_models_download)).assertCountEquals(0)
        assertEquals(emptyList<DownloadChoice>(), data.downloads)
    }

    @Test
    fun kokoroChosenInTheDoneModelStepWaitsForItsDownload() {
        show(NOTHING_SET_UP.copy(models = ModelCheck.Done(listOf(READY_VOICE, ABSENT_KOKORO))))
        openChecklist()
        openModelStep()
        compose.onAllNodesWithText(text(R.string.setup_models_download)).assertCountEquals(0)

        compose.onNodeWithText(text(R.string.voice_kokoro)).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.setup_models_download)).performScrollTo().assertIsDisplayed()
        assertEquals(VoiceChoice.PIPER, data.voiceOptions.value.voice)
    }

    @Test
    fun theModelStepSaysWhenAWiFiCountsItsData() {
        data.download.value = DownloadState.Failed(DownloadFailure.MeteredNetwork(wifi = true))
        show(NOTHING_SET_UP)
        openChecklist()

        compose.onNodeWithText(text(R.string.setup_models_metered_wifi)).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.setup_models_metered)).assertCountEquals(0)
    }

    private class FakeSettingsData : SettingsData {
        override val testMode = MutableStateFlow(true)
        override val listening = MutableStateFlow(ListeningOptions())
        override val commandOptions = MutableStateFlow(CommandOptions())
        override val version = "9.9.9 (99)"
        override var providers: ProviderData? = null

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

        override suspend fun launcherApps(): List<LauncherApp> = apps

        override suspend fun setAgentFreeReviewed() {
            agentFreeReviewed.value = true
        }

        // sub-project 5C: fake screenshot approvals
        val approvals = MutableStateFlow<List<dev.kestrel.app.agent.eyes.ScreenshotApprovalRow>>(emptyList())

        override val screenshotApprovals: kotlinx.coroutines.flow.Flow<List<dev.kestrel.app.agent.eyes.ScreenshotApprovalRow>>
            get() = approvals

        override suspend fun revokeScreenshots(row: dev.kestrel.app.agent.eyes.ScreenshotApprovalRow) {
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

        override val countsCredits: kotlinx.coroutines.flow.Flow<Boolean> get() = credits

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

        override val downloadChoice: kotlinx.coroutines.flow.Flow<DownloadChoice> get() = choice

        override suspend fun setDownloadChoice(choice: DownloadChoice) {
            this.choice.value = choice
        }

        override val modelDownload: kotlinx.coroutines.flow.Flow<DownloadState> get() = download

        override suspend fun downloadModels(choice: DownloadChoice) {
            downloads += choice
        }

        override fun cancelModelDownload() {
            cancels++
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

        override val kokoroFailed = MutableStateFlow(false)
        override val kokoroSlow = MutableStateFlow<Float?>(null)

        override suspend fun setListening(options: ListeningOptions) {
            listening.value = options
        }

        override suspend fun setCommandOptions(options: CommandOptions) {
            commandOptions.value = options
        }

        override suspend fun activityLog() = activity

        override suspend fun networkLog() = network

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

    private companion object {
        val VOICE = Model("tts", Engine.TTS, "Voice", "MIT", "https://example.org", emptyList())
        val SPEECH = Model("asr", Engine.ASR, "Speech", "CC-BY-4.0", "https://example.org", emptyList())
        val READY_VOICE = ModelStatus(VOICE, emptyList(), emptyList())
        private val KOKORO = Model(
            "tts-kokoro", Engine.TTS, "Kokoro", "Apache-2.0", "https://example.org",
            listOf(ModelFile("tts-kokoro/model.onnx", 1, "0".repeat(64))), optional = true,
        )
        val READY_KOKORO = ModelStatus(KOKORO, emptyList(), emptyList())
        val ABSENT_KOKORO = ModelStatus(KOKORO, listOf("tts-kokoro/model.onnx"), emptyList())
        val NOTHING_SET_UP = SetupStatus(
            serviceOn = false,
            microphoneAllowed = false,
            notificationsAllowed = false,
            batteryUnrestricted = false,
            voiceAccessOn = false,
        )
        val EVERYTHING_SET_UP = SetupStatus(
            serviceOn = true,
            microphoneAllowed = true,
            notificationsAllowed = true,
            batteryUnrestricted = true,
            voiceAccessOn = false,
            models = ModelCheck.Done(listOf(READY_VOICE)),
            callsAllowed = true,
            folderChosen = true,
        )
    }
}
