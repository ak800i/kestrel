package dev.kestrel.app

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.conversation.screen.ConversationActions
import dev.kestrel.app.conversation.screen.ConversationScreen
import dev.kestrel.app.conversation.screen.GoalControls
import dev.kestrel.app.conversation.screen.PickerChoices
import dev.kestrel.app.conversation.screen.ScreenUi
import dev.kestrel.app.conversation.screen.SendMeaning
import dev.kestrel.app.conversation.screen.TaskState
import dev.kestrel.app.conversation.screen.TaskWords
import dev.kestrel.app.conversation.screen.TranscriptActions
import dev.kestrel.app.conversation.screen.TranscriptItem
import dev.kestrel.app.conversation.screen.TranscriptList
import dev.kestrel.app.conversation.screen.TranscriptWords
import dev.kestrel.app.customization.screen.CustomizationsTab
import dev.kestrel.app.customization.screen.Tabs
import dev.kestrel.app.customization.screen.TransferButtons
import dev.kestrel.conversation.model.GoalHold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId

/** With Android's largest font, no control of a full-screen page is squeezed off the screen or broken inside a word. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
// Only Android's own text layout gives the labels their true widths.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun text(@StringRes id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) { MaterialTheme(content = content) }
    }

    private fun layout(label: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
        checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(results)
        return results.single()
    }

    private fun cut(line: TextLayoutResult): Boolean = line.isLineEllipsized(0) || line.multiParagraph.maxIntrinsicWidth > line.size.width + 1

    @Test
    fun theThreeTransferButtonsOfCustomizationsAreAllThere() {
        show { Column(Modifier.fillMaxWidth()) { TransferButtons({}, {}, {}) } }

        for (label in listOf(R.string.customizations_import_zip, R.string.customizations_import_folder, R.string.customizations_export)) {
            compose.onNodeWithText(text(label)).assertIsDisplayed()
            assertEquals(text(label), 1, layout(text(label)).lineCount)
        }
    }

    @Test
    fun noTabOfCustomizationsBreaksItsName() {
        show { Tabs(CustomizationsTab.INSTRUCTIONS, waiting = 1) {} }

        for (label in listOf(text(R.string.customizations_instructions), text(R.string.customizations_tab_memory), text(R.string.customizations_review, 1))) {
            assertEquals(label, 1, layout(label).lineCount)
            assertFalse("$label is cut", cut(layout(label)))
        }
    }

    @Test
    fun theConversationScreensTitleIsWhole() {
        val actions = ConversationActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {})
        val ui = ScreenUi(null, emptyList(), null, null, GoalControls.None, true, null, ModelChoice.Auto)
        show { ConversationScreen(ui, "", {}, null, 0, null, PickerChoices(), actions, null, {}) { _, _ -> } }

        assertFalse("the title is cut", cut(layout(text(R.string.conversation_title))))
        compose.onNodeWithText(text(R.string.conversation_new)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_more)).assertIsDisplayed()
    }

    // The state of a task, what Kestrel did for it and the buttons of the bar are the words that the owner acts on.
    @Test
    fun aTasksStateAndItsButtonsAreWhole() {
        val actions = ConversationActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {})
        val ui = ScreenUi(null, emptyList(), null, null, GoalControls.Held(TaskWords.paused(GoalHold.TOUCH)), true, null, ModelChoice.Auto, sends = SendMeaning.CONTINUES)
        val work = TranscriptItem.Work("worked/1", TaskState.NOT_CHECKED, TranscriptWords.worked(124, 754_000), expanded = false, description = "")
        val nothing = TranscriptActions({}, {}, {}, {}, {}, { _, _ -> null }, {}, { 0 }, {})
        show {
            ConversationScreen(ui, "", {}, null, 0, null, PickerChoices(), actions, null, {}) { modifier, _ ->
                TranscriptList(listOf(work), atConversationEnd = true, ZoneId.of("UTC"), nothing, {}, modifier)
            }
        }

        val line = "${TaskState.NOT_CHECKED.words} · ${work.text}"
        compose.onNodeWithText(line, useUnmergedTree = true).assertIsDisplayed()
        assertFalse(line, layout(line).hasVisualOverflow)
        for (label in listOf(R.string.conversation_stop, R.string.conversation_continue, R.string.conversation_send, R.string.conversation_speak)) {
            compose.onNodeWithText(text(label)).assertIsDisplayed()
            assertFalse(text(label), cut(layout(text(label))))
        }
    }
}
