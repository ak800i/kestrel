package dev.kestrel.app.conversation.screen

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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

/** The menu's row of the model, which opens the picker, by which the device tests find it. */
internal const val MODEL_PICKER_TAG = "model-picker"

/** A choice's row in the picker, by which the device tests find it. */
internal fun modelTag(choice: ModelChoice): String = when (choice) {
    ModelChoice.Auto -> "model-auto"
    is ModelChoice.Pinned -> "model-${choice.profileId}-${choice.modelId}"
}

/**
 * The model picker, which the conversation screen's menu opens (spec 22.2.6; plan 8B): the settings' picker ([ModelListDialog]) with Auto first and each profile's models that take tool calls under the profile's name
 * ([choices]), with their hints and the search; a pinned model that no profile offers any more stays chosen, with its
 * warning. When the newest read of the models failed, a line says so above the models of the last read that worked.
 * A choice counts from the conversation's next round ([onChoose]).
 */
@Composable
internal fun ModelPicker(current: ModelChoice, choices: PickerChoices, onDismiss: () -> Unit, onChoose: (ModelChoice) -> Unit) {
    val pinned = pinned(current, choices)
    val chosen: (ModelChoice) -> Unit = {
        onDismiss()
        onChoose(it)
    }
    ModelListDialog(stringResource(R.string.model_picker_title), onDismiss, above = { if (choices.failed) ReadFailed() }) { query ->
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

/** The conversation's choice as the owner knows it: Auto, a model's name, or its id when no profile offers it any more. */
@Composable
internal fun modelName(current: ModelChoice, choices: PickerChoices): String = when (current) {
    ModelChoice.Auto -> stringResource(R.string.model_auto)
    is ModelChoice.Pinned -> pinned(current, choices)?.name ?: current.modelId
}

private fun pinned(current: ModelChoice, choices: PickerChoices) = choices.profiles.flatMap { it.models }.firstOrNull { it.choice == current }

private fun matching(profile: PickerProfile, query: String): List<ModelOption> =
    ModelOptions.matching(profile.models.map { ModelOption(it.entry, it.price) }, query)

@Composable
private fun ReadFailed() = Text(
    stringResource(R.string.model_picker_failed),
    color = MaterialTheme.colorScheme.error,
    style = MaterialTheme.typography.bodySmall,
)
