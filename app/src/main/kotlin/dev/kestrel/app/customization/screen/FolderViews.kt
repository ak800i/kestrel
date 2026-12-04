package dev.kestrel.app.customization.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus

/**
 * The folder above the tabs (spec 22.3.7 and 22.4.2), kept short so that the list, the editor and the review's buttons keep
 * their room also with a large font or the keyboard up (plan 8D, the fix round after Task 9, D): one line with the folder's
 * state and "Choose a folder" (always, so that the owner can choose another), Kestrel's README when its write went wrong,
 * and the new files that wait for the next scan. While a folder is to be chosen (None, Revoked, Missing), "How to choose a
 * folder" opens what the folder is for, how to choose one and what it is for others, in a dialog that scrolls. While a
 * folder is chosen, in any state but None, "Write to the folder…" opens the list of what Kestrel keeps only in its
 * encrypted store ([write]; plan 8F).
 */
@Composable
internal fun FolderLine(status: FolderStatus, choose: () -> Unit, write: () -> Unit) {
    var how by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(CustomizationTexts.state(status) ?: stringResource(R.string.customizations_folder), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = choose) { Text(stringResource(R.string.customizations_choose_folder)) }
            }
            if (status.readmeIncomplete) Text(CustomizationTexts.README_INCOMPLETE, style = MaterialTheme.typography.bodySmall)
            if (status.left > 0) Text(pluralStringResource(R.plurals.customizations_folder_left, status.left, status.left), style = MaterialTheme.typography.bodySmall)
            if (toChoose(status.state)) TextButton(onClick = { how = true }) { Text(stringResource(R.string.customizations_folder_how)) }
            if (status.state != FolderState.NONE) TextButton(onClick = write) { Text(stringResource(R.string.customizations_write_to_folder)) }
        }
    }
    if (how) {
        AlertDialog(
            onDismissRequest = { how = false },
            title = { Text(stringResource(R.string.customizations_folder_how)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (paragraph in CustomizationTexts.CHOOSING) Text(paragraph, style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    how = false
                    choose()
                }) { Text(stringResource(R.string.customizations_choose_folder)) }
            },
            dismissButton = { TextButton(onClick = { how = false }) { Text(stringResource(R.string.customizations_ok)) } },
        )
    }
}

// The states in which the owner has a folder to choose (spec 22.4.2: None, Revoked and Missing).
private fun toChoose(state: FolderState): Boolean = state == FolderState.NONE || state == FolderState.REVOKED || state == FolderState.MISSING

/** The files of the folder that Kestrel does not use (spec 22.4.4), each with its reason. */
@Composable
internal fun NotUsedList(status: FolderStatus) {
    if (status.notUsed.isEmpty()) return
    Text(stringResource(R.string.customizations_not_used), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    for (file in status.notUsed) {
        Text(file.path, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        Text(CustomizationTexts.notUsed(file.kind), style = MaterialTheme.typography.bodySmall)
    }
}
