package dev.kestrel.app.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import dev.kestrel.providers.catalog.InputKind
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.catalog.ToolMode
import dev.kestrel.providers.client.ModelOffer
import dev.kestrel.providers.client.ModelRefresh
import dev.kestrel.providers.cost.Price
import dev.kestrel.providers.cost.PriceChoice
import dev.kestrel.providers.profiles.ModelRole
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The model picker of the profile page and the add flow, and the refresh's states (spec 10.6; plan 2026-12-26). */
@RunWith(RobolectricTestRunner::class)
class ModelChoiceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private val known = PriceChoice(Price(0.1, 0.5), known = true)
    private val luna = ModelOption(ModelEntry("gpt-6-luna", "GPT-6 Luna", contextWindow = 400_000, input = setOf(InputKind.TEXT, InputKind.IMAGE), reasoning = true), known)
    private val opus = ModelOption(ModelEntry("claude-opus-5.6", "Claude Opus 5.6"), PriceChoice(Price(5.0, 25.0), known = false))
    private val nano = ModelOption(ModelEntry("gpt-5.4-nano", "GPT-5.4 nano", toolMode = ToolMode.JSON), PriceChoice(Price.FREE, known = true))
    private val options = ModelOptions.of(listOf(luna.entry, opus.entry, nano.entry)) { id -> listOf(luna, opus, nano).first { it.entry.id == id }.price }

    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
    private val inGroup = hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

    private fun picker(selected: String, notOffered: Boolean = false, refresh: RefreshControl? = null, onChoose: (String) -> Unit = {}) {
        compose.setContent {
            MaterialTheme { ModelPickerDialog(ModelRole.LIGHTWEIGHT, options, selected, notOffered, refresh, onChoose) {} }
        }
    }

    private fun refresh(state: RefreshState, refreshedAt: Long? = null, onRefresh: () -> Unit = {}) =
        RefreshControl(state, refreshedAt, enabled = true, chosen = { if (it == ModelRole.LIGHTWEIGHT) "gpt-6-luna" else "gpt-old" }, onRefresh = onRefresh)

    @Test
    fun theRowsAreOneRadioGroupSortedByNameWithTheChosenOneSelected() {
        picker("gpt-6-luna")

        assertEquals(listOf("Claude Opus 5.6", "GPT-5.4 nano", "GPT-6 Luna"), options.map { it.entry.name })
        compose.onNodeWithText("GPT-6 Luna").assert(radio).assert(inGroup).assertIsSelected()
        compose.onNodeWithText("Claude Opus 5.6").assert(radio).assert(inGroup).assertIsNotSelected()
        compose.onNodeWithText("GPT-5.4 nano").assert(radio).assert(inGroup).assertIsNotSelected()
    }

    @Test
    fun aTapOnARowChoosesItsModel() {
        var chosen: String? = null
        picker("gpt-6-luna") { chosen = it }

        compose.onNodeWithText("Claude Opus 5.6").performClick()

        assertEquals("claude-opus-5.6", chosen)
    }

    @Test
    fun theSearchFiltersByNameOrIdAndSaysWhenNothingMatches() {
        picker("gpt-6-luna")
        val search = compose.onNode(hasSetTextAction() and hasText(text(R.string.providers_search_models)))

        search.performTextInput("OPUS")
        compose.onNodeWithText("Claude Opus 5.6").assert(radio)
        assertEquals(0, compose.onAllNodes(hasText("GPT-6 Luna")).fetchSemanticsNodes().size)

        search.performTextReplacement("5.4-nano")
        compose.onNodeWithText("GPT-5.4 nano").assert(radio)

        search.performTextReplacement("no such model")
        compose.onNodeWithText(text(R.string.providers_no_match)).assertExists()
    }

    @Test
    fun aChosenModelThatIsNotOfferedAnyMoreStaysSelectedWithItsWarning() {
        picker("gpt-old", notOffered = true)

        compose.onNodeWithText("gpt-old").assert(radio).assert(inGroup).assertIsSelected()
        compose.onNodeWithText(text(R.string.providers_not_offered_detail), substring = true).assertExists()
        compose.onNodeWithText("GPT-6 Luna").assertIsNotSelected()
    }

    @Test
    fun eachRowShowsItsHintsFromTheCatalog() {
        picker("gpt-6-luna")

        val sep = " · "
        compose.onNodeWithText(
            listOf(
                text(R.string.providers_hint_context, "400K"),
                text(R.string.providers_hint_price, "0.10", "0.50"),
                text(R.string.providers_hint_images),
                text(R.string.providers_hint_reasoning),
            ).joinToString(sep),
        ).assertExists()
        compose.onNodeWithText(text(R.string.providers_hint_unknown_price)).assertExists()
        compose.onNodeWithText(listOf(text(R.string.providers_hint_free), text(R.string.providers_hint_json)).joinToString(sep)).assertExists()
    }

    @Test
    fun theRefreshButtonRunsOnceAndShowsItsRunningState() {
        var state: RefreshState by mutableStateOf(RefreshState.Idle)
        var taps = 0
        compose.setContent {
            MaterialTheme {
                RefreshModels(
                    refresh(state, refreshedAt = 0L) {
                        taps++
                        state = RefreshState.Running
                    },
                )
            }
        }

        compose.onNode(hasText(text(R.string.providers_refresh)) and hasClickAction()).assertIsEnabled().performClick()

        compose.onNode(hasText(text(R.string.providers_refreshing)) and hasClickAction()).assertIsNotEnabled()
        assertEquals(1, taps)
    }

    @Test
    fun aDoneRefreshNamesTheNewModelsAndAChosenModelThatIsGone() {
        val done = ModelRefresh(ModelOffer(listOf(luna.entry, opus.entry), 2L), listOf(opus.entry), listOf(ModelRole.VERSATILE))
        compose.setContent { MaterialTheme { RefreshModels(refresh(RefreshState.Done(done))) } }

        compose.onNodeWithText(text(R.string.providers_refresh_new_names, "Claude Opus 5.6"), substring = true).assertExists()
        compose.onNodeWithText(text(R.string.providers_refresh_gone, text(R.string.providers_versatile), "gpt-old"), substring = true).assertExists()
    }

    @Test
    fun aDoneRefreshWithManyNewModelsCountsThem() {
        val many = (1..5).map { ModelEntry("m$it", "Model $it") }
        val done = ModelRefresh(ModelOffer(many, 2L), many, emptyList())
        compose.setContent { MaterialTheme { RefreshModels(refresh(RefreshState.Done(done))) } }

        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.providers_refresh_new_count, 5, 5)).assertExists()
    }

    @Test
    fun aFailedRefreshSaysThatKestrelKeepsTheListThatItHad() {
        compose.setContent { MaterialTheme { RefreshModels(refresh(RefreshState.Failed("No network."))) } }

        compose.onNodeWithText(text(R.string.providers_refresh_failed, "No network.")).assertExists()
        compose.onNode(hasText(text(R.string.providers_refresh)) and hasClickAction()).assertIsEnabled()
    }

    @Test
    fun theRoleRowNamesTheRoleAndTheModelAndOpensThePicker() {
        var opened = 0
        compose.setContent { MaterialTheme { RoleModelRow(ModelRole.VERSATILE, "gpt-old", null, notOffered = true) { opened++ } } }

        val row = compose.onNode(hasText(text(R.string.providers_versatile), substring = true) and hasClickAction())
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        compose.onNodeWithText(text(R.string.providers_not_offered_detail), substring = true).assertExists()
        row.performClick()

        assertEquals(1, opened)
    }
}
