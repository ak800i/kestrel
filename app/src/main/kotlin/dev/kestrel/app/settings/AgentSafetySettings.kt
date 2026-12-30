package dev.kestrel.app.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.app.R
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.AgentFreeChanges
import dev.kestrel.safety.Mode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** A mode with its name and spec 12.3's sentence for it, as the Safety page and the conversation screen say them. */
internal class ModeChoice(val mode: Mode, @StringRes val title: Int, @StringRes val detail: Int) {
    companion object {
        fun of(mode: Mode): ModeChoice = MODES.first { it.mode == mode }
    }
}

private val MODES = listOf(
    ModeChoice(Mode.STANDARD, R.string.safety_mode_standard, R.string.safety_mode_standard_detail),
    ModeChoice(Mode.RELAXED, R.string.safety_mode_relaxed, R.string.safety_mode_relaxed_detail),
    ModeChoice(Mode.FULL_AUTO, R.string.safety_mode_full_auto, R.string.safety_mode_full_auto_detail),
)

/**
 * The Safety page's parts for the agent (design D26 of sub-project 5): the mode with spec 12.3's sentence for each and the
 * security floor's note, test mode's names (the owner's e-mail addresses, his name in WhatsApp, the name of his Viber notes
 * chat; D18), and the agent-free apps with "Add an app", "Remove" and "Suggestions" (D16). Every choice is stored at once,
 * also when the owner leaves the page right after it.
 */
@Composable
internal fun AgentSafetySettings(data: SettingsData) {
    val safety by data.safety.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val current = safety ?: return
    SectionTitle(stringResource(R.string.safety_mode))
    for (choice in MODES) {
        DetailedChoice(choice.title, stringResource(choice.detail), selected = current.mode == choice.mode) {
            now(scope) { data.setSafety { it.copy(mode = choice.mode) } }
        }
    }
    Text(stringResource(R.string.safety_floor), style = MaterialTheme.typography.bodyMedium)
    SectionTitle(stringResource(R.string.safety_test_names))
    NameField(R.string.safety_owner_emails, current.ownerEmails.joinToString(", ")) { text ->
        now(scope) { data.setSafety { it.copy(ownerEmails = ownerEmails(text)) } }
    }
    NameField(R.string.safety_whatsapp_name, current.whatsappOwnName.orEmpty()) { text ->
        now(scope) { data.setSafety { it.copy(whatsappOwnName = text.trim().ifEmpty { null }) } }
    }
    NameField(R.string.safety_viber_name, current.viberSelfChatName) { text ->
        now(scope) { data.setSafety { it.copy(viberSelfChatName = text.trim().ifEmpty { VIBER_DEFAULT }) } }
    }
    Text(stringResource(R.string.safety_viber_unchecked), style = MaterialTheme.typography.bodySmall)
    AgentFreeList(data)
}

/** One of a page's choices with what it does; the whole row is one radio button, so that its title names it for Voice Access and TalkBack. */
@Composable
internal fun DetailedChoice(@StringRes title: Int, detail: String, selected: Boolean, enabled: Boolean = true, onChoose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onChoose)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private const val VIBER_DEFAULT = "My Notes"

// At once, so that the write is queued also when the owner leaves the page right after the change.
private fun now(scope: CoroutineScope, change: suspend () -> Unit) {
    scope.launch(start = CoroutineStart.UNDISPATCHED) { change() }
}

/** A text field that starts with the stored [value] and stores each change, without the stored value moving the cursor. */
@Composable
private fun NameField(@StringRes label: Int, value: String, onChange: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            onChange(it)
        },
        label = { Text(stringResource(label)) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

// The owner's apps by their names, and one line that opens the others by their packages, the only name that Kestrel has for them.
@Composable
private fun AgentFreeRows(changes: AgentFreeChanges, apps: List<LauncherApp>, onRemove: (String) -> Unit) {
    var othersOpen by rememberSaveable { mutableStateOf(false) }
    val (own, others) = AgentFreeEdits.parts(changes, apps)
    for (app in own) AgentFreeRow(app.label) { onRemove(app.packageName) }
    if (others.isEmpty()) return
    TextButton(onClick = { othersOpen = !othersOpen }) { Text(pluralStringResource(R.plurals.safety_other_apps, others.size, others.size)) }
    if (othersOpen) {
        Text(stringResource(R.string.safety_other_apps_detail), style = MaterialTheme.typography.bodySmall)
        for (packageName in others) AgentFreeRow(packageName) { onRemove(packageName) }
    }
}

@Composable
private fun AgentFreeRow(name: String, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onRemove) { Text(stringResource(R.string.safety_remove)) }
    }
}

@Composable
private fun AgentFreeList(data: SettingsData) {
    val changes by data.agentFree.collectAsState(initial = null)
    var read by remember { mutableStateOf<List<LauncherApp>?>(null) }
    LaunchedEffect(Unit) { read = data.launcherApps() }
    var adding by rememberSaveable { mutableStateOf(false) }
    var suggesting by rememberSaveable { mutableStateOf(false) }
    val ticked = remember { mutableStateListOf<String>() }
    val scope = rememberCoroutineScope()
    val current = changes ?: return
    val apps = read.orEmpty()
    SectionTitle(stringResource(R.string.safety_agent_free))
    Text(stringResource(R.string.safety_agent_free_detail), style = MaterialTheme.typography.bodySmall)
    if (read != null) AgentFreeRows(current, apps) { packageName -> now(scope) { data.setAgentFree { AgentFreeEdits.remove(it, packageName) } } }
    Row {
        Button(onClick = { adding = !adding }, Modifier.padding(end = 8.dp)) { Text(stringResource(R.string.safety_add_app)) }
        Button(onClick = { suggesting = !suggesting }) { Text(stringResource(R.string.safety_suggestions)) }
    }
    if (adding) {
        val list = AgentFreeApps.from(current)
        for (app in apps.filter { !list.isAgentFree(it.packageName) }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }) {
            TextButton(onClick = { now(scope) { data.setAgentFree { AgentFreeEdits.add(it, app.packageName) } } }) { Text(app.label) }
        }
    }
    if (suggesting) {
        val suggestions = AgentFreeEdits.suggestions(current, apps)
        if (suggestions.isEmpty()) Text(stringResource(R.string.safety_no_suggestions), style = MaterialTheme.typography.bodyMedium)
        for (app in suggestions) {
            val on = app.packageName in ticked
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(value = on, role = Role.Checkbox) { if (it) ticked += app.packageName else ticked -= app.packageName }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = on, onCheckedChange = null)
                Text(app.label, Modifier.padding(start = 8.dp))
            }
        }
        Row {
            if (suggestions.isNotEmpty()) {
                Button(onClick = {
                    val chosen = ticked.toList()
                    ticked.clear()
                    suggesting = false
                    now(scope) {
                        data.setAgentFree { stored -> chosen.fold(stored) { edits, packageName -> AgentFreeEdits.add(edits, packageName) } }
                        data.setAgentFreeReviewed()
                    }
                }, Modifier.padding(end = 8.dp)) { Text(stringResource(R.string.safety_add_ticked)) }
            }
            TextButton(onClick = {
                ticked.clear()
                suggesting = false
                now(scope) { data.setAgentFreeReviewed() }
            }) { Text(stringResource(R.string.safety_none_of_these)) }
        }
    }
}
