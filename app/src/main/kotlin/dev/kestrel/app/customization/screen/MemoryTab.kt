package dev.kestrel.app.customization.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.FactsRead
import dev.kestrel.customization.memory.MemoryRead
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.ItemSummary

/**
 * The Memory tab (spec 22.3.7; plan 8E): the memory items in the store's order, the facts saved before 1.2.0 first, each
 * with its entries, the private ones marked, a shadowed key named; an entry is edited or deleted in place, a file gets a new
 * entry, and "New memory file" opens the editor. Each change goes through the model, which the writer's checks guard.
 *
 * Every unsaved text has one home, the model's [CustomizationsState.entryDrafts], keyed to its target ([EntryKey]), which
 * outlives the tab and a rotation and never enters the saved state's Bundle, which Android writes outside Kestrel's
 * encrypted store (as plan 8C's editor keeps its drafts). A field keeps a plain copy of its draft while it is shown.
 */
@Composable
internal fun MemoryTab(state: CustomizationsState, actions: CustomizationsActions) {
    val items = state.view?.items.orEmpty().filter { it.kind == ItemKind.FACTS || it.kind == ItemKind.MEMORY }
        .sortedWith(compareBy(CustomizationStore.ORDER) { it.path })
    Column {
        if (items.isEmpty()) Text(CustomizationTexts.NO_MEMORY, style = MaterialTheme.typography.bodyMedium)
        for (item in items) MemoryItem(item, state.shadowed, state.entryDrafts, actions)
        val name = EntryKey(null, null, null)
        NewEntry(CustomizationTexts.NEW_MEMORY_FILE, name, state.entryDrafts, actions) { actions.newMemoryFile(it) }
    }
}

@Composable
private fun MemoryItem(item: ItemSummary, shadowed: Set<Pair<String, Int>>, drafts: Map<EntryKey, String>, actions: CustomizationsActions) {
    Card(Modifier.padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(CustomizationTexts.title(item), style = MaterialTheme.typography.titleSmall)
            if (item.private) Text("🔒 " + CustomizationTexts.PRIVATE, style = MaterialTheme.typography.labelSmall)
            Text(CustomizationTexts.use(item.read), style = MaterialTheme.typography.bodySmall)
            entries(item).forEachIndexed { index, entry ->
                val key = EntryKey(item.id, item.approved, index)
                val written = EntryText.written(entry)
                EntryRow(written, key, drafts[key], (item.path to index) in shadowed, actions, onSave = { actions.changeEntry(item.path, written, it, key) }) {
                    actions.removeEntry(item.path, written)
                }
            }
            (Layout.check(item.path) as? PathCheck.Memory)?.let { file ->
                val key = EntryKey(item.id, item.approved, null)
                NewEntry(CustomizationTexts.ADD_ENTRY, key, drafts, actions) { actions.addEntry(file.name, it, key) }
            }
        }
    }
}

@Composable
private fun EntryRow(written: String, key: EntryKey, draft: String?, shadowed: Boolean, actions: CustomizationsActions, onSave: (String) -> Unit, onDelete: () -> Unit) {
    if (draft == null) {
        Row {
            Text(written, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { actions.draftEntry(key, written) }) { Text(CustomizationTexts.EDIT) }
            TextButton(onClick = onDelete) { Text(CustomizationTexts.DELETE) }
        }
        if (shadowed) Text(CustomizationTexts.SHADOWED, style = MaterialTheme.typography.labelSmall)
    } else {
        var text by remember(key) { mutableStateOf(draft) }
        OutlinedTextField(text, { text = it; actions.draftEntry(key, it) }, singleLine = true)
        Row {
            TextButton(onClick = { onSave(text) }) { Text(CustomizationTexts.SAVE) }
            TextButton(onClick = { actions.draftEntry(key, null) }) { Text(CustomizationTexts.CANCEL) }
        }
    }
}

@Composable
private fun NewEntry(label: String, key: EntryKey, drafts: Map<EntryKey, String>, actions: CustomizationsActions, onAdd: (String) -> Unit) {
    val draft = drafts[key]
    // A draft that the model dropped (a written entry, or a revision that moved on) empties the field.
    var text by remember(key, draft == null) { mutableStateOf(draft.orEmpty()) }
    Row {
        OutlinedTextField(text, { text = it; actions.draftEntry(key, it.ifEmpty { null }) }, Modifier.weight(1f), label = { Text(label) }, singleLine = true)
        TextButton(onClick = { onAdd(text) }, enabled = text.isNotBlank()) { Text(CustomizationTexts.ADD) }
    }
}

// An item's entries as the tab shows them: a memory file's or a facts item's, in their order.
private fun entries(item: ItemSummary): List<MemoryEntry> = when (val read = item.read) {
    is ItemRead.Memory -> (read.read as? MemoryRead.Used)?.entries.orEmpty()
    is ItemRead.Facts -> (read.read as? FactsRead.Used)?.facts?.let(FactsFormat::entries).orEmpty()
    else -> emptyList()
}
