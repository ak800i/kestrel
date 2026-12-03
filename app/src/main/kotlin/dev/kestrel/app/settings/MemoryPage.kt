package dev.kestrel.app.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.memory.Routine
import dev.kestrel.app.R
import dev.kestrel.commands.text.Normalizer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * What Kestrel's settings still hold of its memory, for the Memory page (design D22, D23 and D26 of sub-project 5; plan
 * 8E): the routines, the counts of finished tasks by signature and the contacts that recent tasks found. The aliases,
 * facts and route notes are on the Customizations screen. toString prints only counts (D25).
 */
data class MemoryView(
    val routines: List<Routine> = emptyList(),
    val signatures: Map<String, Int> = emptyMap(),
    val foundContacts: List<String> = emptyList(),
) {
    override fun toString(): String = "MemoryView(routines=${routines.size}, signatures=${signatures.size}, foundContacts=${foundContacts.size})"
}

/**
 * The Memory page (design D26 of sub-project 5; spec 11.9, 15 and 18.8; plan 8E): the line that names where the aliases,
 * facts, notes and learned routes went (the Customizations screen's Memory tab), the routines (rename, edit the phrasings,
 * delete), the finished tasks' signatures and the contacts that recent tasks found, and "Delete all memory" with a
 * confirmation, which deletes those three. The page reads memory again after each change.
 */
@Composable
internal fun MemoryPage(data: SettingsData, onBack: () -> Unit) {
    var memory by remember { mutableStateOf<MemoryView?>(null) }
    var reads by remember { mutableIntStateOf(0) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reads) { memory = data.memory() }
    // At once, so that the change is queued also when the owner leaves the page right after it; then the page reads again.
    val change: (suspend () -> Unit) -> Unit = { block -> scope.launch(start = CoroutineStart.UNDISPATCHED) { block(); reads++ } }
    PageHeader(stringResource(R.string.settings_memory), onBack)
    val current = memory ?: run {
        Text(stringResource(R.string.memory_loading), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Text(stringResource(R.string.memory_moved), style = MaterialTheme.typography.bodyMedium)
    Heading(R.string.memory_routines)
    if (current.routines.isEmpty()) Text(stringResource(R.string.memory_none), style = MaterialTheme.typography.bodyMedium)
    for (routine in current.routines) {
        RoutineCard(routine, onSave = { edited -> change { data.replaceRoutine(routine.name, edited) } }, onDelete = { change { data.deleteRoutine(routine.name) } })
    }
    Heading(R.string.memory_signatures)
    if (current.signatures.isEmpty()) Text(stringResource(R.string.memory_none), style = MaterialTheme.typography.bodyMedium)
    for ((signature, count) in current.signatures) {
        Text(pluralStringResource(R.plurals.memory_signature_runs, count, signature, count), style = MaterialTheme.typography.bodyMedium)
    }
    Heading(R.string.memory_found_contacts)
    if (current.foundContacts.isEmpty()) Text(stringResource(R.string.memory_none), style = MaterialTheme.typography.bodyMedium)
    for (name in current.foundContacts) Text(name, style = MaterialTheme.typography.bodyMedium)
    Button(onClick = { deleting = true }, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.memory_delete_all)) }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            text = { Text(stringResource(R.string.memory_delete_all_question)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    change { data.deleteAllMemory() }
                }) { Text(stringResource(R.string.memory_delete_all_confirm)) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.memory_cancel)) } },
        )
    }
}

@Composable
private fun Heading(id: Int) {
    Text(stringResource(id), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun RoutineCard(routine: Routine, onSave: (Routine) -> Unit, onDelete: () -> Unit) {
    var name by rememberSaveable(routine.name) { mutableStateOf(routine.name) }
    var phrasings by rememberSaveable(routine.name) { mutableStateOf(routine.phrasings.joinToString("\n")) }
    val lines = Normalizer.lines(phrasings).map { it.trim() }.filter { it.isNotEmpty() }
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.memory_routine_name)) })
            OutlinedTextField(phrasings, { phrasings = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.memory_routine_phrasings)) })
            Row {
                TextButton(
                    onClick = { onSave(routine.copy(name = name.trim(), phrasings = lines)) },
                    enabled = name.isNotBlank() && lines.isNotEmpty(),
                ) { Text(stringResource(R.string.memory_save)) }
                TextButton(onClick = onDelete) { Text(stringResource(R.string.memory_delete)) }
            }
        }
    }
}
