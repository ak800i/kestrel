package dev.kestrel.app.customization.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.customization.memory.FactsPlan
import dev.kestrel.customization.memory.FactsPublisher
import dev.kestrel.customization.memory.FactsWrite
import dev.kestrel.customization.memory.StayingEntry
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.PublishResult
import dev.kestrel.customization.store.Publishable
import dev.kestrel.customization.store.Stays
import dev.kestrel.customization.store.publishable

/**
 * "Write to the folder…"'s list as the screen shows it (spec 22.5.6 and 22.6.4; plan 8F, "Changes to the design" 13): the
 * private [items] that the store held when the dialog opened, and the ids of those whose switch is [on], none at first.
 * toString prints only counts.
 */
internal data class WriteChoice(val items: List<Publishable>, val on: Set<String> = emptySet()) {
    override fun toString(): String = "WriteChoice(items=${items.size}, on=${on.size})"

    companion object {
        /** Whether [item] has a switch: all of it may go, or a `facts` item whose plan writes at least one file. */
        fun writable(item: Publishable): Boolean = when (val stays = item.stays) {
            null -> true
            is Stays.Facts -> stays.plan.files.isNotEmpty()
            is Stays.Gate, Stays.TooLarge -> false
        }
    }
}

/** What "Write" did with one switched item: it [Written] files into the store's publication, the item [Stayed], or it [Changed]. */
internal sealed interface WriteOutcome {
    val item: Publishable

    /** [paths] became public and go into the folder at its next sync; [staying] are the entries of a `facts` item that stay. */
    class Written(override val item: Publishable, val paths: List<String>, val staying: List<StayingEntry>) : WriteOutcome {
        override fun toString(): String = "Written(${paths.size}, staying=${staying.size})"
    }

    class Stayed(override val item: Publishable, val stays: Stays) : WriteOutcome {
        override fun toString(): String = "Stayed($stays)"
    }

    class Changed(override val item: Publishable) : WriteOutcome {
        override fun toString(): String = "Changed"
    }
}

/** What the dialog's part may do on the Customizations screen: read and change the screen's [state], and read the store again ([refresh]). */
internal interface WriteHost {
    val state: CustomizationsState

    fun update(change: (CustomizationsState) -> CustomizationsState)

    suspend fun refresh()
}

/**
 * "Write to the folder…" (spec 22.5.6 and 22.6.4; plan 8F, "Changes to the design" 13 to 15), which the folder's line opens
 * while the context has a folder: every private item with a switch, off by default ([open]); "Write" ([write]) publishes
 * each switched item at the revision that the list showed, by the store's publication ([CustomizationStore.publish]) or,
 * for a `facts` item, by writing its entries into memory files ([FactsPublisher.write]), then asks [folder] for one sync,
 * and says what it wrote and what stays and why.
 */
internal class WriteToFolderPart(
    private val store: CustomizationStore,
    private val folder: CustomizationsFolder,
    private val host: WriteHost,
) {
    private val facts = FactsPublisher(store)

    /** Opens the dialog over the private items as the store holds them now, every switch off. */
    suspend fun open() {
        val items = store.publishable()
        host.update { it.copy(writing = WriteChoice(items)) }
    }

    /** The switch of [item]; one without a switch ([WriteChoice.writable]) stays off. */
    fun switch(item: String, on: Boolean) = host.update { state ->
        val choice = state.writing ?: return@update state
        val writable = choice.items.any { it.item == item && WriteChoice.writable(it) }
        state.copy(writing = choice.copy(on = if (on && writable) choice.on + item else choice.on - item))
    }

    fun close() = host.update { it.copy(writing = null) }

    /** "Write": the switched items, then one sync when anything was written, and the sentence of what was written and what stays. */
    suspend fun write() {
        val choice = host.state.writing ?: return
        val outcomes = choice.items.filter { it.item in choice.on }.map { publish(it) }
        if (outcomes.any { it is WriteOutcome.Written && it.paths.isNotEmpty() }) folder.changed()
        host.refresh()
        host.update { it.copy(writing = null, message = CustomizationTexts.wroteToFolder(outcomes)) }
    }

    // The store's publication decides by the item's kind: a facts item stays in the store, and its entries go instead, by
    // the plan that the dialog showed; without a shown plan nothing of it was shown to commit, so it counts as changed.
    private suspend fun publish(item: Publishable): WriteOutcome = when (val result = store.publish(item.item, item.approved)) {
        is PublishResult.Done -> WriteOutcome.Written(item, listOf(item.path), emptyList())
        PublishResult.StoreOnly -> (item.stays as? Stays.Facts)?.let { writeFacts(item, it.plan) } ?: WriteOutcome.Changed(item)
        PublishResult.Changed -> WriteOutcome.Changed(item)
        is PublishResult.Gate -> WriteOutcome.Stayed(item, Stays.Gate(result.result))
        PublishResult.TooLarge -> WriteOutcome.Stayed(item, Stays.TooLarge)
    }

    // A facts item's entries by the plan that the dialog showed: the write commits exactly that plan, or nothing when the
    // memory changed since, so the sentence names the entries that really stay.
    private suspend fun writeFacts(item: Publishable, shown: FactsPlan): WriteOutcome = when (val written = facts.write(item.item, item.approved, shown)) {
        is FactsWrite.Done -> WriteOutcome.Written(item, written.paths, shown.staying)
        FactsWrite.Changed -> WriteOutcome.Changed(item)
    }

    override fun toString(): String = "WriteToFolderPart"
}

/** The dialog of "Write to the folder…": each private item with its switch and what stays of it, then "Write" and "Cancel". */
@Composable
internal fun WriteToFolderDialog(choice: WriteChoice, actions: CustomizationsActions) {
    AlertDialog(
        onDismissRequest = actions.closeWrite,
        title = { Text(stringResource(R.string.customizations_write_to_folder)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (choice.items.isEmpty()) CustomizationTexts.NOTHING_PRIVATE else CustomizationTexts.WRITE_INTRO, style = MaterialTheme.typography.bodyMedium)
                for (item in choice.items) {
                    val writable = WriteChoice.writable(item)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(CustomizationTexts.publishable(item), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                            item.stays?.let { Text(CustomizationTexts.stays(it), style = MaterialTheme.typography.bodySmall) }
                        }
                        Switch(checked = item.item in choice.on, onCheckedChange = { on -> actions.switchWrite(item.item, on) }, enabled = writable)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = actions.write, enabled = choice.on.isNotEmpty()) { Text(stringResource(R.string.customizations_write)) } },
        dismissButton = { TextButton(onClick = actions.closeWrite) { Text(CustomizationTexts.CANCEL) } },
    )
}
