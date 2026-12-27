package dev.kestrel.app.conversation.screen

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R
import dev.kestrel.app.agent.PickerProfile
import dev.kestrel.app.settings.ModelListDialog
import dev.kestrel.app.settings.ModelOption
import dev.kestrel.app.settings.ModelOptions
import dev.kestrel.app.settings.ModelRow
import dev.kestrel.app.settings.NoMatch
import dev.kestrel.app.settings.NotOfferedRow
import dev.kestrel.app.settings.modelHints

/** The model picker's button, by which the device tests find it. */
internal const val MODEL_PICKER_TAG = "model-picker"

/** A choice's row in the picker, by which the device tests find it. */
internal fun modelTag(choice: ModelChoice): String = when (choice) {
    ModelChoice.Auto -> "model-auto"
    is ModelChoice.Pinned -> "model-${choice.profileId}-${choice.modelId}"
}

/**
 * The model picker in the conversation screen's top bar (spec 22.2.6; plan 8B): the conversation's choice, and the settings'
 * picker ([ModelListDialog]) with Auto first and each profile's models that take tool calls under the profile's name
 * ([choices]), with their hints and the search; a pinned model that no profile offers any more stays chosen, with its
 * warning. When the newest read of the models failed, a line says so above the models of the last read that worked.
 * Opening it reads the models again ([onOpen]); a choice counts from the conversation's next round ([onChoose]).
 */
@Composable
internal fun ModelPicker(current: ModelChoice, choices: PickerChoices, onOpen: () -> Unit, onChoose: (ModelChoice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val pinned = choices.profiles.flatMap { it.models }.firstOrNull { it.choice == current }
    val name = when (current) {
        ModelChoice.Auto -> stringResource(R.string.model_auto)
        is ModelChoice.Pinned -> pinned?.name ?: current.modelId
    }
    TextButton(
        onClick = {
            onOpen()
            open = true
        },
        modifier = Modifier.testTag(MODEL_PICKER_TAG),
    ) { Text(stringResource(R.string.model_picker, name)) }
    if (!open) return
    val chosen: (ModelChoice) -> Unit = {
        open = false
        onChoose(it)
    }
    ModelListDialog(stringResource(R.string.model_picker_title), onDismiss = { open = false }, above = { if (choices.failed) ReadFailed() }) { query ->
        item {
            val auto = ModelChoice.Auto
            ModelRow(stringResource(R.string.model_auto), stringResource(R.string.model_auto_detail), current == auto, Modifier.testTag(modelTag(auto))) { chosen(auto) }
        }
        if (current is ModelChoice.Pinned && pinned == null && choices.profiles.isNotEmpty()) item { NotOfferedRow(current.modelId) { chosen(current) } }
        val sections = choices.profiles.map { it to matching(it, query) }.filter { (_, models) -> models.isNotEmpty() }
        for ((profile, models) in sections) {
            item { Text(profile.name, Modifier.padding(top = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall) }
            items(models) { option ->
                val choice = ModelChoice.Pinned(profile.profileId, option.entry.id)
                ModelRow(option.entry.name, modelHints(option), choice == current, Modifier.testTag(modelTag(choice))) { chosen(choice) }
            }
        }
        if (sections.isEmpty() && query.isNotBlank()) item { NoMatch() }
    }
}

private fun matching(profile: PickerProfile, query: String): List<ModelOption> =
    ModelOptions.matching(profile.models.map { ModelOption(it.entry, it.price) }, query)

@Composable
private fun ReadFailed() = Text(
    stringResource(R.string.model_picker_failed),
    color = MaterialTheme.colorScheme.error,
    style = MaterialTheme.typography.bodySmall,
)
