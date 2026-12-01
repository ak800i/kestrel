package dev.kestrel.app.conversation.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R

/** The model picker's button, by which the device tests find it. */
internal const val MODEL_PICKER_TAG = "model-picker"

/** A choice's row in the picker's menu, by which the device tests find it. */
internal fun modelTag(choice: ModelChoice): String = when (choice) {
    ModelChoice.Auto -> "model-auto"
    is ModelChoice.Pinned -> "model-${choice.profileId}-${choice.modelId}"
}

/**
 * The model picker in the conversation screen's top bar (spec 22.2.6; plan 8B): the conversation's choice, and a menu with
 * Auto and each profile's models that take tool calls under the profile's name ([choices]), and, when the newest read of
 * the models failed, a line that says so above the models of the last read that worked. Opening it reads the models again
 * ([onOpen]); a choice counts from the conversation's next round ([onChoose]). The menu is a window of its own, guarded as
 * the screen's are, and it inherits the screen's `FLAG_SECURE`.
 */
@Composable
internal fun ModelPicker(current: ModelChoice, choices: PickerChoices, onOpen: () -> Unit, onChoose: (ModelChoice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = when (current) {
        ModelChoice.Auto -> stringResource(R.string.model_auto)
        is ModelChoice.Pinned -> choices.profiles.flatMap { it.models }.firstOrNull { it.choice == current }?.name ?: current.modelId
    }
    val chosen: (ModelChoice) -> Unit = {
        open = false
        onChoose(it)
    }
    Box {
        TextButton(
            onClick = {
                onOpen()
                open = true
            },
            modifier = Modifier.testTag(MODEL_PICKER_TAG),
        ) { Text(stringResource(R.string.model_picker, name)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            GuardWindow()
            if (choices.failed) {
                Text(
                    stringResource(R.string.model_picker_failed),
                    Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Choice(stringResource(R.string.model_auto), stringResource(R.string.model_auto_detail), ModelChoice.Auto, current, chosen)
            for (profile in choices.profiles) {
                Text(profile.name, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                for (model in profile.models) Choice(model.name, null, model.choice, current, chosen)
            }
        }
    }
}

@Composable
private fun Choice(label: String, detail: String?, choice: ModelChoice, current: ModelChoice, onChoose: (ModelChoice) -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(label)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        onClick = { onChoose(choice) },
        modifier = Modifier.testTag(modelTag(choice)).semantics { selected = choice == current },
        trailingIcon = { if (choice == current) Text("✓") },
    )
}
