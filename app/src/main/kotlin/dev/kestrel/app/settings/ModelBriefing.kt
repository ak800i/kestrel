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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.tools.Tools
import dev.kestrel.app.R
import dev.kestrel.app.conversation.screen.Chunks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * What every request of a run carries before its turns (spec 22.2.1, item 2; plan 8B): the system prompt that the
 * datamarking switch chooses ([marked]), and each tool with its description and its parameters. The transcript leaves
 * them out of each request and the About page shows them once.
 */
internal object ModelBriefing {
    fun text(marked: Boolean): String = buildString {
        append(if (marked) SystemPrompt.MARKED else SystemPrompt.TEXT)
        append("\n\nThe tools that every request carries:")
        for (tool in Tools.ALL) append("\n\n${tool.name}: ${tool.description}\n${PRETTY.encodeToString(JsonObject.serializer(), tool.parameters)}")
    }

    private val PRETTY = Json { prettyPrint = true }
}

/** "What Kestrel tells the model", in chunks of [Chunks], as the datamarking switch stands now. */
@Composable
internal fun ModelBriefingPage(data: SettingsData, onBack: () -> Unit) {
    val advanced by data.advanced.collectAsState(initial = null)
    val marking = advanced?.marking
    val chunks = remember(marking) { marking?.let { Chunks.of(ModelBriefing.text(it)) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item { PageHeader(stringResource(R.string.about_briefing), onBack) }
        if (chunks == null) {
            item { Text(stringResource(R.string.about_reading)) }
        } else {
            items(chunks) { Text(it, Modifier.padding(vertical = 4.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
