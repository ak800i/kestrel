package dev.kestrel.app.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.app.R
import dev.kestrel.app.providers.ProviderTexts
import dev.kestrel.providers.signin.Entries
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

private const val BRAVE_KEYS_URL = "https://api-dashboard.search.brave.com/"

@StringRes
internal fun networkTitle(access: NetworkAccess): Int = when (access) {
    NetworkAccess.RESTRICTED -> R.string.network_restricted
    NetworkAccess.FULL -> R.string.network_full
}

/**
 * The page "Network access" (spec 15, D55): what Kestrel may reach on the network for a task, and the owner's key for the
 * search service, which the page takes and never shows again. A change counts from the next round of a goal, as on the
 * Advanced page.
 */
@Composable
internal fun NetworkAccessPage(data: SettingsData, onBack: () -> Unit) {
    val chosen by data.networkAccess.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    PageHeader(stringResource(R.string.settings_network_access), onBack)
    for (access in NetworkAccess.entries) {
        val detail = if (access == NetworkAccess.FULL) R.string.network_full_detail else R.string.network_restricted_detail
        DetailedChoice(networkTitle(access), detail, selected = chosen == access, enabled = chosen != null) {
            // At once, so that the write is queued also when the owner leaves the page right after the tap.
            scope.launch(start = CoroutineStart.UNDISPATCHED) { data.setNetworkAccess(access) }
        }
    }
    SearchKeySection(data)
}

@Composable
private fun SearchKeySection(data: SettingsData) {
    val saved by data.searchKeySaved.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var entered by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    SectionTitle(stringResource(R.string.network_key))
    saved?.let { Text(stringResource(if (it) R.string.network_key_saved else R.string.network_key_none), Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium) }
    SecretField(entered, { entered = it }, stringResource(R.string.network_key))
    problem?.let { Text(it) }
    Row {
        Button(
            enabled = entered.isNotBlank(),
            onClick = {
                val key = Entries.apiKey(entered)
                problem = if (key == null) ProviderTexts.KEY_CHARACTERS else null
                if (key != null) {
                    entered = ""
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { data.saveSearchKey(key) }
                }
            },
        ) { Text(stringResource(R.string.network_key_save)) }
        if (saved == true) {
            TextButton(onClick = { scope.launch(start = CoroutineStart.UNDISPATCHED) { data.removeSearchKey() } }) {
                Text(stringResource(R.string.network_key_remove))
            }
        }
    }
    TextButton(onClick = { uri.openUri(BRAVE_KEYS_URL) }) { Text(stringResource(R.string.network_key_page)) }
}
