package dev.kestrel.app.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import dev.kestrel.privacy.logs.LogEntry
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NetworkLogEntryTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun onlyARequestThatReadTheWebIsMarkedAsWeb() {
        val provider = NetworkEvent("POST", "api.example.com", "/v1/chat", 2_048, 512, 200, NetworkOutcome.COMPLETED)
        val web = NetworkEvent("GET", "birds.example", "/a", 100, 512, 200, NetworkOutcome.COMPLETED, web = true)
        val mark = ApplicationProvider.getApplicationContext<Context>().getString(R.string.log_network_web)

        compose.setContent {
            MaterialTheme {
                Column {
                    NetworkLogEntry(LogEntry(2, 2_000, provider))
                    NetworkLogEntry(LogEntry(1, 1_000, web))
                }
            }
        }

        compose.onAllNodesWithText(mark).assertCountEquals(1)
        compose.onAllNodesWithText("GET birds.example/a").assertCountEquals(1)
    }
}
