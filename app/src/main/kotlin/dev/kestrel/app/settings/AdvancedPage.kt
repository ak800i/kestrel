package dev.kestrel.app.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import dev.kestrel.app.R
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * The page "Advanced" (design D13 of sub-project 6; spec 15): the switch "Mark untrusted text" and what it does, which
 * shows the owner's choice, or Kestrel's default while he has made none, and the switch "Use data tools" (plan 9B,
 * decision 20). A change counts from the next round of a goal, also when the owner leaves the page right after it, as on
 * the Listening page.
 */
@Composable
internal fun AdvancedPage(data: SettingsData, onBack: () -> Unit) {
    val advanced by data.advanced.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    PageHeader(stringResource(R.string.settings_advanced), onBack)
    OptionSwitch(R.string.advanced_datamarking, R.string.advanced_datamarking_detail, advanced?.marking) { on ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) { data.setAdvanced { it.copy(datamarking = on) } }
    }
    OptionSwitch(R.string.advanced_data_tools, R.string.advanced_data_tools_detail, advanced?.dataTools) { on ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) { data.setAdvanced { it.copy(dataTools = on) } }
    }
}
