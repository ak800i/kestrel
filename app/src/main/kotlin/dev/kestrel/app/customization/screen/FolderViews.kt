package dev.kestrel.app.customization.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus

/**
 * The folder above the tabs (spec 22.3.7 and 22.4.2): its state with what to do, "Choose a folder" (always, so that the
 * owner can choose another), how to choose one, what the folder is for others, and Kestrel's README when its write went
 * wrong (plan 8D).
 */
@Composable
internal fun FolderLine(status: FolderStatus, choose: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(R.string.customizations_folder), style = MaterialTheme.typography.titleSmall)
            CustomizationTexts.state(status)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (status.state == FolderState.NONE || status.state == FolderState.REVOKED || status.state == FolderState.MISSING) {
                Text(CustomizationTexts.CHOOSE_HOW, style = MaterialTheme.typography.bodySmall)
                Text(CustomizationTexts.READABLE, style = MaterialTheme.typography.bodySmall)
                Text(CustomizationTexts.SYNC_APP, style = MaterialTheme.typography.bodySmall)
            }
            if (status.readmeIncomplete) Text(CustomizationTexts.README_INCOMPLETE, style = MaterialTheme.typography.bodySmall)
            if (status.left > 0) Text(stringResource(R.string.customizations_folder_left, status.left), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = choose) { Text(stringResource(R.string.customizations_choose_folder)) }
        }
    }
}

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
