package dev.kestrel.app.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.app.R
import dev.kestrel.app.providers.ProviderTexts
import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A profile page's models with the page's fake data (spec 10.6; plan 2026-12-26): "Refresh models" adds a model that the
 * picker then chooses, keeps a chosen model that the provider dropped and says so, and keeps the list when it fails. It
 * runs on Robolectric in the quick gate and on kestrel-api37b through `scripts\connected-test.ps1`; it signs nothing in.
 */
@RunWith(AndroidJUnit4::class)
class ProfileModelsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val data = FakeProviderData()

    private fun text(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    private fun listed(id: String, name: String) = DiscoveredModel(id, name, tools = true)

    private val luna = listed("gpt-6-luna", "GPT-6 Luna")
    private val terra = listed("gpt-6.1-terra", "GPT-6.1 Terra")
    private val opus = listed("claude-opus-5.6", "Claude Opus 5.6")

    private fun openProfile(stored: List<DiscoveredModel>) {
        data.setting.value = ProvidersSetting(listOf(PROFILE), defaultProfileId = PROFILE.id)
        data.stored = ModelList(stored, 1L)
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { ProvidersPage(data) {} } } }
        compose.onAllNodes(hasText("Copilot (${text(R.string.providers_default)})") and hasClickAction()).onFirst().performScrollTo().performClick()
    }

    private fun refresh() {
        compose.onNode(hasText(text(R.string.providers_refresh)) and hasClickAction()).performScrollTo().performClick()
    }

    private fun shows(label: String): Boolean = compose.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun role(role: ModelRole) = compose.onNode(hasText(text(if (role == ModelRole.LIGHTWEIGHT) R.string.providers_lightweight else R.string.providers_versatile)) and hasClickAction())

    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    @Test
    fun aRefreshAddsAModelThatThePickerThenChooses() {
        data.providerList = listOf(luna, terra, opus)
        openProfile(listOf(luna, terra))

        refresh()
        compose.waitUntil(5_000) { shows(text(R.string.providers_refresh_new_names, "Claude Opus 5.6")) }
        role(ModelRole.VERSATILE).performScrollTo().performClick()
        compose.onNode(hasText("GPT-6.1 Terra") and radio).assertIsSelected()
        compose.onNode(hasText("Claude Opus 5.6") and radio).assertIsNotSelected().performClick()
        compose.waitUntil(5_000) { data.models.isNotEmpty() }

        assertEquals(listOf(Triple(PROFILE.id, ModelRole.VERSATILE, ProfileModel("claude-opus-5.6"))), data.models)
        assertEquals(false, shows(text(R.string.providers_search_models)))
        role(ModelRole.VERSATILE).assert(hasText("Claude Opus 5.6"))
    }

    @Test
    fun aChosenModelThatARefreshDropsStaysChosenAndThePageSaysSo() {
        data.providerList = listOf(luna)
        openProfile(listOf(luna, terra))

        refresh()
        val gone = text(R.string.providers_refresh_gone, text(R.string.providers_versatile), "gpt-6.1-terra")
        compose.waitUntil(5_000) { shows(gone) }

        role(ModelRole.VERSATILE).assert(hasText(text(R.string.providers_not_offered_detail)))
        assertEquals(emptyList<Any>(), data.models)
        assertEquals("gpt-6.1-terra", data.setting.value.profiles.single().versatile.id)

        // One tap takes the model that the page suggests; until then nothing changed.
        compose.onNodeWithText(text(R.string.providers_use_instead, "GPT-6 Luna")).performScrollTo().performClick()
        compose.waitUntil(5_000) { data.models.isNotEmpty() }
        assertEquals(listOf(Triple(PROFILE.id, ModelRole.VERSATILE, ProfileModel("gpt-6-luna"))), data.models)
        compose.waitUntil(5_000) { !shows(text(R.string.providers_not_offered_detail)) }
        assertEquals(false, shows(text(R.string.providers_use_instead, "GPT-6 Luna")))
    }

    @Test
    fun aRefreshThatRunsTurnsItsButtonOffAndOneThatFailsKeepsTheList() {
        val gate = CompletableDeferred<Unit>()
        data.refreshGate = gate
        data.refreshError = ProviderError.Unreachable
        openProfile(listOf(luna, terra))

        refresh()
        compose.waitUntil(5_000) { shows(text(R.string.providers_refreshing)) }
        gate.complete(Unit)
        val label = data.catalog.provider(PROFILE.providerId)!!.label
        compose.waitUntil(5_000) { shows(text(R.string.providers_refresh_failed, ProviderTexts.check(ProviderError.Unreachable, label, true))) }

        role(ModelRole.VERSATILE).performScrollTo().performClick()
        compose.onNode(hasText("GPT-6 Luna") and radio).assertIsNotSelected()
        compose.onNode(hasText("GPT-6.1 Terra") and radio).assertIsSelected()
    }

    private companion object {
        val PROFILE = Profile(
            "test-copilot", "Copilot", "github-copilot", "github-copilot", AuthMethod.DEVICE_CODE, "test-copilot-token",
            lightweight = ProfileModel("gpt-6-luna"), versatile = ProfileModel("gpt-6.1-terra"),
        )
    }
}
