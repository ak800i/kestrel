package dev.kestrel.app.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.kestrel.app.R
import dev.kestrel.app.clockForm
import dev.kestrel.app.conversation.screen.GuardWindow
import dev.kestrel.app.dateAndTime
import dev.kestrel.providers.catalog.InputKind
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.catalog.ModelStatus
import dev.kestrel.providers.catalog.ToolMode
import dev.kestrel.providers.client.ModelRefresh
import dev.kestrel.providers.cost.PriceChoice
import dev.kestrel.providers.profiles.ModelRole
import java.util.Locale

/** A row of the model picker: the model and the price that Kestrel counts for it ([ProviderData.price], spec 10.6). */
internal data class ModelOption(val entry: ModelEntry, val price: PriceChoice)

/** The picker's rows (plan 2026-12-26, decision 1). */
internal object ModelOptions {
    /** The rows sorted by name, so that a long list reads in a known order. */
    fun of(rows: List<ModelEntry>, price: (String) -> PriceChoice): List<ModelOption> =
        rows.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).map { ModelOption(it, price(it.id)) }

    /** The options whose name or ID holds [query], whatever its case; every option for a blank query. */
    fun matching(options: List<ModelOption>, query: String): List<ModelOption> {
        val wanted = query.trim()
        if (wanted.isEmpty()) return options
        return options.filter { it.entry.name.contains(wanted, ignoreCase = true) || it.entry.id.contains(wanted, ignoreCase = true) }
    }
}

/** Where "Refresh models" stands (plan 2026-12-26, decision 2). */
internal sealed interface RefreshState {
    data object Idle : RefreshState

    data object Running : RefreshState

    data class Done(val refresh: ModelRefresh) : RefreshState

    /** [problem] is the page's sentence for the error ([ProviderTexts]), which names no value of the owner's. */
    data class Failed(val problem: String) : RefreshState
}

/**
 * The refresh as the page and the picker show it: its [state], the time of the stored list, whether it may run (not for a
 * borrowed sign-in that the owner switched off), each role's chosen model for the sentence on a model that is gone, and
 * the action.
 */
internal class RefreshControl(
    val state: RefreshState,
    val refreshedAt: Long?,
    val enabled: Boolean,
    val chosen: (ModelRole) -> String,
    val onRefresh: () -> Unit,
)

/**
 * "Refresh models" and its status line. While a refresh runs, the button is off and says so, so that a second tap cannot
 * start a second one. The status line is a polite live region, so that TalkBack reads what the refresh changed.
 */
@Composable
internal fun RefreshModels(control: RefreshControl) {
    val running = control.state is RefreshState.Running
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = control.enabled && !running, onClick = control.onRefresh) {
                Text(stringResource(if (running) R.string.providers_refreshing else R.string.providers_refresh))
            }
            if (running) CircularProgressIndicator(Modifier.padding(start = 12.dp).size(24.dp))
        }
        val status = when (val state = control.state) {
            RefreshState.Idle -> control.refreshedAt?.let { stringResource(R.string.providers_models_read, LocalContext.current.clockForm.dateAndTime(it)) }
                ?: stringResource(R.string.providers_models_never_read)
            RefreshState.Running -> null
            is RefreshState.Done -> doneText(state.refresh, control.chosen)
            is RefreshState.Failed -> stringResource(R.string.providers_refresh_failed, state.problem)
        }
        status?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun doneText(refresh: ModelRefresh, chosen: (ModelRole) -> String): String {
    val added = refresh.added
    val first = when {
        added.isEmpty() -> stringResource(R.string.providers_refresh_no_new)
        added.size <= NAMED_NEW_MODELS -> stringResource(R.string.providers_refresh_new_names, added.joinToString(", ") { it.name })
        else -> pluralStringResource(R.plurals.providers_refresh_new_count, added.size, added.size)
    }
    val gone = refresh.notOffered.map { stringResource(R.string.providers_refresh_gone, roleTitle(it), chosen(it)) }
    return (listOf(first) + gone).joinToString("\n")
}

/** A refresh names up to this many new models; above it, it counts them. */
private const val NAMED_NEW_MODELS = 3

@Composable
internal fun roleTitle(role: ModelRole): String =
    stringResource(if (role == ModelRole.LIGHTWEIGHT) R.string.providers_lightweight else R.string.providers_versatile)

/** The model that Kestrel suggests in place of one that is gone, by its [name]; [onUse] takes it. */
internal class Replacement(val name: String, val onUse: () -> Unit)

@Composable
internal fun UseInstead(replacement: Replacement) =
    Button(onClick = replacement.onUse) { Text(stringResource(R.string.providers_use_instead, replacement.name)) }

/**
 * One role's model on the page: the role, the model's name and hints ([option] is null while the list loads or when the
 * provider no longer offers it), and the warning for a model that is not offered any more. The row is one button, which
 * opens the picker; below a model that is gone, a button of its own takes the [replacement].
 */
@Composable
internal fun RoleModelRow(role: ModelRole, modelId: String, option: ModelOption?, notOffered: Boolean, replacement: Replacement? = null, onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.providers_choose_model), role = Role.Button, onClick = onOpen)
            .padding(vertical = 8.dp),
    ) {
        Text(roleTitle(role), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(if (role == ModelRole.LIGHTWEIGHT) R.string.providers_lightweight_detail else R.string.providers_versatile_detail),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(option?.entry?.name ?: modelId, style = MaterialTheme.typography.bodyLarge)
        option?.let { Text(modelHints(it), style = MaterialTheme.typography.bodySmall) }
        if (notOffered) {
            Text(stringResource(R.string.providers_not_offered_detail), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (notOffered) replacement?.let { UseInstead(it) }
}

/**
 * The model picker (plan 2026-12-26, decision 1): a full-screen dialog with the role as its title, Close, the refresh
 * when the profile exists ([refresh]), a search field and one radio group of the models, sorted by name, each with its
 * hints. A chosen model that the provider no longer offers ([notOffered]) comes first, selected, with its warning. A tap on
 * a row chooses it ([onChoose]); the caller closes the picker.
 */
@Composable
internal fun ModelPickerDialog(
    role: ModelRole,
    options: List<ModelOption>,
    selectedId: String,
    notOffered: Boolean,
    refresh: RefreshControl?,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModelListDialog(roleTitle(role), onDismiss, above = { refresh?.let { RefreshModels(it) } }) { query ->
        if (notOffered) item { NotOfferedRow(selectedId) { onChoose(selectedId) } }
        val shown = ModelOptions.matching(options, query)
        items(shown, key = { it.entry.id }) { option ->
            ModelRow(option.entry.name, modelHints(option), selected = option.entry.id == selectedId) { onChoose(option.entry.id) }
        }
        if (shown.isEmpty() && query.isNotBlank()) item { NoMatch() }
    }
}

/**
 * The one form of Kestrel's model pickers, the settings' and the conversation screen's (spec 10.6 and 22.2.6): a full-screen
 * dialog with its [title], Close, what stands [above] the list, a search field, and one radio group of [rows] for the
 * field's words. The dialog is a window of its own, guarded as the screen's are (design 12.2 of sub-project 7).
 */
@Composable
internal fun ModelListDialog(title: String, onDismiss: () -> Unit, above: @Composable () -> Unit, rows: LazyListScope.(query: String) -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GuardWindow()
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.providers_close)) }
                }
                above()
                var query by rememberSaveable { mutableStateOf("") }
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    label = { Text(stringResource(R.string.providers_search_models)) },
                    singleLine = true,
                )
                LazyColumn(Modifier.weight(1f).fillMaxWidth().selectableGroup()) { rows(query) }
            }
        }
    }
}

/** A chosen model that is not offered any more: it stays chosen, with its warning. */
@Composable
internal fun NotOfferedRow(modelId: String, onClick: () -> Unit) =
    ModelRow(modelId, stringResource(R.string.providers_not_offered_detail), selected = true, onClick = onClick)

@Composable
internal fun NoMatch() = Text(stringResource(R.string.providers_no_match), Modifier.padding(vertical = 8.dp))

/** One radio row: one selectable node with the radio-button role; its radio button has no click of its own. */
@Composable
internal fun ModelRow(name: String, hints: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (hints.isNotEmpty()) Text(hints, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The model's hints, from the catalog and the provider's list, joined by " · ": window, price, images, reasoning, JSON actions, status. */
@Composable
internal fun modelHints(option: ModelOption): String {
    val entry = option.entry
    val parts = buildList {
        entry.contextWindow?.let { add(stringResource(R.string.providers_hint_context, tokens(it))) }
        add(priceHint(option.price))
        if (InputKind.IMAGE in entry.input) add(stringResource(R.string.providers_hint_images))
        if (entry.reasoning) add(stringResource(R.string.providers_hint_reasoning))
        if (entry.toolMode == ToolMode.JSON) add(stringResource(R.string.providers_hint_json))
        when (entry.status) {
            ModelStatus.PREVIEW -> add(stringResource(R.string.providers_hint_preview))
            ModelStatus.DEPRECATED -> add(stringResource(R.string.providers_hint_deprecated))
            ModelStatus.AVAILABLE -> Unit
        }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun priceHint(choice: PriceChoice): String = when {
    choice.planUsage -> stringResource(R.string.providers_hint_plan)
    !choice.known -> stringResource(R.string.providers_hint_unknown_price)
    choice.price.input == 0.0 && choice.price.output == 0.0 -> stringResource(R.string.providers_hint_free)
    else -> stringResource(R.string.providers_hint_price, money(choice.price.input), money(choice.price.output))
}

private fun money(dollars: Double): String = String.format(Locale.ROOT, "%.2f", dollars)

/** A window in tokens as "400K" or "1M". */
private fun tokens(count: Int): String = when {
    count >= MILLION -> String.format(Locale.ROOT, "%.1f", count / MILLION.toDouble()).removeSuffix(".0") + "M"
    count >= THOUSAND -> "${count / THOUSAND}K"
    else -> count.toString()
}

private const val MILLION = 1_000_000
private const val THOUSAND = 1_000
