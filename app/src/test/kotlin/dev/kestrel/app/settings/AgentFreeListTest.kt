package dev.kestrel.app.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.app.R
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.AgentFreeChanges
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The Safety page's agent-free apps (spec 12.5): the owner's apps by their names, the others behind one line. */
@RunWith(RobolectricTestRunner::class)
class AgentFreeListTest {
    @get:Rule
    val compose = createComposeRule()

    private val resources = ApplicationProvider.getApplicationContext<Context>().resources
    private val bank = "rs.example.mojabanka"
    private val gone = "org.example.gone"
    private val data = FakeSettingsData().apply {
        apps = listOf(LauncherApp("Moja Banka", bank, null), LauncherApp("Recipes", "org.example.recipes", null))
        agentFree.value = AgentFreeChanges(added = listOf(bank, gone))
        storedAgentFree = agentFree.value
    }

    private fun others(count: Int) = resources.getQuantityString(R.plurals.safety_other_apps, count, count)

    private fun show() = compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { AgentSafetySettings(data) } } }

    private fun shown(text: String): Int = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun theOwnersAppsStandByNameAndOneLineOpensTheOthers() {
        show()
        assertEquals(1, shown("Moja Banka"))
        assertEquals("one app has a Remove button", 1, shown(resources.getString(R.string.safety_remove)))
        assertEquals(0, shown(gone))

        val line = others(AgentFreeApps.SHIPPED.size + 1)
        compose.onNodeWithText(line).performScrollTo().performClick()

        for (packageName in AgentFreeApps.SHIPPED + gone) assertEquals(packageName, 1, shown(packageName))
        compose.onNodeWithText(gone).performScrollTo().assertIsDisplayed()

        compose.onNodeWithText(line).performScrollTo().performClick()
        assertEquals(0, shown(gone))
    }

    // Until the apps are read, no app counts as one that he does not have.
    @Test
    fun nothingIsCountedBeforeTheAppsAreRead() {
        check(data.appsRead.tryLock())
        show()
        compose.waitForIdle()
        assertEquals(0, shown(others(AgentFreeApps.SHIPPED.size + 2)))

        data.appsRead.unlock()
        compose.waitForIdle()
        assertEquals(1, shown(others(AgentFreeApps.SHIPPED.size + 1)))
    }
}
