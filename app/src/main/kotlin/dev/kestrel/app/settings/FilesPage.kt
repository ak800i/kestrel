package dev.kestrel.app.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R

/**
 * The page "All files access" (spec 15, D56): how Android's two accesses of the file tools stand, each with the button that
 * opens Android's page for it. Only Android holds them, so the page has no switch of its own.
 */
@Composable
internal fun FilesPage(status: SetupStatus, onAction: (SetupAction) -> Unit, onBack: () -> Unit) {
    PageHeader(stringResource(R.string.settings_files), onBack)
    Access(
        R.string.files_all,
        status.allFiles,
        if (status.allFiles) R.string.files_all_on_detail else R.string.files_all_off_detail,
        R.string.files_all_open,
    ) { onAction(SetupAction.ALL_FILES_ACCESS) }
    Text(stringResource(R.string.files_all_limit), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    Access(
        R.string.files_installer,
        status.installerAllowed,
        R.string.files_installer_detail,
        R.string.files_installer_open,
    ) { onAction(SetupAction.INSTALLER_ACCESS) }
}

@Composable
private fun Access(@StringRes title: Int, on: Boolean, @StringRes detail: Int, @StringRes button: Int, onOpen: () -> Unit) {
    SectionTitle(stringResource(title))
    Text("${stringResource(if (on) R.string.files_on else R.string.files_off)}: ${stringResource(detail)}", style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(onClick = onOpen, Modifier.padding(top = 8.dp)) { Text(stringResource(button)) }
}
