package dev.kestrel.app.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.app.R
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@StringRes
internal fun networkTitle(access: NetworkAccess): Int = when (access) {
    NetworkAccess.RESTRICTED -> R.string.network_restricted
    NetworkAccess.FULL -> R.string.network_full
}

/**
 * The page "Network access" (spec 15, D55): what Kestrel may reach on the network for a task. A change counts from the next
 * round of a goal, as on the Advanced page.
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
}
