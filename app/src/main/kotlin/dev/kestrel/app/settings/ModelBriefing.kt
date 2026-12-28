package dev.kestrel.app.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.Tools
import dev.kestrel.app.R
import dev.kestrel.app.conversation.screen.Chunks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * What every request of a run carries before its turns (spec 22.2.1, item 2; plan 8B): the system prompt that the
 * datamarking switch chooses ([marked]) for the owner's [capabilities] ("Use data tools", plan 9B, "Network access", D55, and All-files access, D56), and each tool that
 * they offer with its description and its parameters. The transcript leaves them out of each request and the About page
 * shows them once.
 */
internal object ModelBriefing {
    fun text(marked: Boolean, capabilities: Capabilities): String = buildString {
        append(SystemPrompt.of(capabilities, marked))
        append("\n\nThe tools that every request carries:")
        for (tool in Tools.offered(capabilities)) append("\n\n${tool.name}: ${tool.description}\n${PRETTY.encodeToString(JsonObject.serializer(), tool.parameters)}")
    }

    private val PRETTY = Json { prettyPrint = true }
}

/**
 * "What Kestrel tells the model", in chunks of [Chunks], as the datamarking switch, "Use data tools", "Network
 * access" and Android's All-files access ([allFiles]) stand now; the text, which holds every
 * tool's JSON, is built and cut off the main thread.
 */
@Composable
internal fun ModelBriefingPage(data: SettingsData, allFiles: Boolean, onBack: () -> Unit) {
    val advanced by data.advanced.collectAsState(initial = null)
    val network by data.networkAccess.collectAsState(initial = null)
    val marking = advanced?.marking
    val webSearch by data.webSearch.collectAsState(initial = null)
    val capabilities = advanced?.let { switches -> network?.let { access -> webSearch?.let { Capabilities.of(switches.dataTools, access, it, allFiles) } } }
    val chunks by produceState<List<String>?>(null, marking, capabilities) {
        value = if (marking == null || capabilities == null) null else withContext(Dispatchers.Default) { Chunks.of(ModelBriefing.text(marking, capabilities)) }
    }
    val shown = chunks
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item { PageHeader(stringResource(R.string.about_briefing), onBack) }
        if (shown == null) {
            item { Text(stringResource(R.string.about_reading)) }
        } else {
            items(shown) { Text(it, Modifier.padding(vertical = 4.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
