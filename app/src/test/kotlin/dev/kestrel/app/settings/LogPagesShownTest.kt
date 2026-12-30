package dev.kestrel.app.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.privacy.logs.LogStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h2400dp")
class LogPagesShownTest {
    @get:Rule
    val compose = createComposeRule()

    private val data = FakeSettingsData()
    private val opened = mutableListOf<ConversationId>()

    private fun text(@StringRes id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private fun showActivity() = compose.setContent { MaterialTheme { ActivityLogPage(data, {}, { opened += it }, {}) { SampleLogs.NOW } } }

    private fun showNetwork() = compose.setContent { MaterialTheme { NetworkLogPage(data, {}, {}) { SampleLogs.NOW } } }

    private val alarm = SampleLogs().task("2026-12-30T07:42:00", "Set an alarm").step("set_alarm", "set_alarm 06:45 → ok (1 item).").end("FINISHED", "It is set.")

    @Test
    fun aTapShowsATasksStepsAndASecondOneTheLogsOwnEntries() {
        data.activity = alarm.activity()
        showActivity()
        compose.onAllNodesWithText("Set an alarm: 06:45").assertCountEquals(0)

        compose.onNodeWithText("Set an alarm", substring = true).performClick()
        compose.onAllNodesWithText("category=", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Set an alarm: 06:45").performClick()

        // The last entry, the end, stands behind the line after the step.
        for (entry in data.activity.drop(1)) compose.onNodeWithText(entry.event.text).assertExists()
        compose.onNodeWithText(text(R.string.log_task_exported, checkNotNull(data.activity.first().event.taskId))).assertExists()
    }

    @Test
    fun theLinkToTheConversationShowsOnlyWhileItIsKept() {
        data.activity = alarm.activity()
        showActivity()
        compose.onNodeWithText("Set an alarm", substring = true).performClick()
        compose.onAllNodesWithText(text(R.string.log_task_conversation)).assertCountEquals(0)

        val id = ConversationId("0123456789abcdef0123456789abcdef")
        data.conversation = id
        compose.onNodeWithText("It is set.", substring = true).performClick()
        compose.onNodeWithText("It is set.", substring = true).performClick()
        compose.onNodeWithText(text(R.string.log_task_conversation)).performClick()

        assertEquals(listOf(id), opened)
    }

    @Test
    fun theNetworkPageNamesTheTaskAndShowsARequestsFactsAtATap() {
        data.activity = alarm.activity()
        data.network = alarm.network()
        showNetwork()

        compose.onNodeWithText("Set an alarm").assertExists()
        compose.onAllNodesWithText("POST api.githubcopilot.com/responses").assertCountEquals(0)
        compose.onNodeWithText(text(R.string.log_contact, ContactPurpose.PROVIDER.words, "1 request"), substring = true).performClick()

        compose.onNodeWithText("POST api.githubcopilot.com/responses").assertExists()
        compose.onNodeWithText(text(R.string.log_network_status, 200)).assertExists()
    }

    @Test
    fun earlierEntriesComeAtATap() {
        val log = SampleLogs().at("2026-12-30T07:00:00")
        repeat(LogStore.DEFAULT_LIMIT + 1) { log.note("note $it") }
        data.activity = log.activity()
        showActivity()
        val list = compose.onNode(hasScrollAction())

        val earlier = text(R.string.logs_earlier)
        list.performScrollToNode(hasText(earlier))
        compose.onAllNodesWithText("note 0").assertCountEquals(0)
        compose.onNodeWithText(earlier).performClick()

        list.performScrollToNode(hasText("note 0"))
        compose.onAllNodesWithText(earlier).assertCountEquals(0)
    }
}
