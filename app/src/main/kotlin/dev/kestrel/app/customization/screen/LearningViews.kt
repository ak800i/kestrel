package dev.kestrel.app.customization.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.app.customization.LearnedRoute
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.learning.OutOfDate
import dev.kestrel.customization.learning.StoppedRoutine
import dev.kestrel.customization.learning.UnitKind
import dev.kestrel.customization.store.RemovalKind
import dev.kestrel.customization.store.RemovalSummary

// The Review tab's learning (spec 22.3.7, 22.8 and 22.8.2; plan 8H, Task 9): the switch, the units that may be out of date,
// the stopped routines and the removals, each with its buttons. A deletion asks once, as the Skills tab's does.

/** The switch "Suggest memories, instructions and skills" (spec 22.8; D49), one row that toggles as one. */
@Composable
internal fun LearningSwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(on, onCheckedChange = null)
    }
}

/** The app routes that Kestrel learns without asking (plan 9B, Task 13): the owner's switch and each learned route with "Forget route". */
@Composable
internal fun LearnedRoutesSection(auto: Boolean, routes: List<LearnedRoute>, actions: CustomizationsActions) {
    Text(stringResource(R.string.customizations_routes_title), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
    LearningSwitchRow(stringResource(R.string.customizations_routes_auto), auto, actions.autoRoutes)
    for (route in routes) {
        Text(stringResource(R.string.customizations_route, route.app, route.path), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { actions.forgetRoute(route) }) { Text(stringResource(R.string.customizations_route_forget)) }
    }
}

/** A unit that may be out of date: its text, its path, the sentence with its failed tasks, and Edit, Delete and Keep. */
@Composable
internal fun OutOfDateCard(unit: OutOfDate, actions: CustomizationsActions) {
    var deleting by rememberSaveable(unit.unit) { mutableStateOf(false) }
    LearningCard(unit.text, unit.path, CustomizationTexts.outOfDate(unit.failedRuns)) {
        TextButton(onClick = { actions.editOutOfDate(unit) }) { Text(CustomizationTexts.EDIT) }
        TextButton(onClick = { deleting = true }) { Text(CustomizationTexts.DELETE) }
        TextButton(onClick = { actions.keep(unit.unit) }) { Text(CustomizationTexts.KEEP) }
    }
    if (deleting) {
        val question = if (unit.kind == UnitKind.SKILL) CustomizationTexts.deleteSkillQuestion(unit.text) else CustomizationTexts.deleteQuestion(unit.text)
        Confirm(question, stringResource(R.string.customizations_delete), onConfirm = {
            deleting = false
            actions.deleteOutOfDate(unit)
        }) { deleting = false }
    }
}

/** A routine that its replays turned off: the sentence with its step, and "Turn on again", Edit and Delete. */
@Composable
internal fun StoppedRoutineCard(routine: StoppedRoutine, actions: CustomizationsActions) {
    var deleting by rememberSaveable(routine.item) { mutableStateOf(false) }
    LearningCard(CustomizationTexts.stopped(routine.name, routine.step), routine.path, null) {
        TextButton(onClick = { actions.turnOn(routine.item) }) { Text(CustomizationTexts.TURN_ON) }
        TextButton(onClick = { actions.editRoutine(routine) }) { Text(CustomizationTexts.EDIT) }
        TextButton(onClick = { deleting = true }) { Text(CustomizationTexts.DELETE) }
    }
    if (deleting) {
        Confirm(CustomizationTexts.deleteQuestion(routine.path), stringResource(R.string.customizations_delete), onConfirm = {
            deleting = false
            actions.deleteRoutine(routine)
        }) { deleting = false }
    }
}

/**
 * A removal of the learning loop: what it removed, from where, why, and "Put back"; a removed skill's plain copies in a
 * chosen folder ([folder]) are named, as a deletion names them (spec 22.3.8).
 */
@Composable
internal fun RemovalCard(removal: RemovalSummary, folder: Boolean, actions: CustomizationsActions) {
    val plainCopies = Layout.skillOf(removal.path)?.takeIf { folder && removal.kind == RemovalKind.SKILL }?.let(CustomizationTexts::removedPlainCopies)
    LearningCard(removal.text, removal.path, listOfNotNull(CustomizationTexts.REMOVED, plainCopies).joinToString(" ")) {
        TextButton(onClick = { actions.putBack(removal.id) }) { Text(CustomizationTexts.PUT_BACK) }
    }
}

@Composable
private fun LearningCard(text: String, path: String, sentence: String?, buttons: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Text(path, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            sentence?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { buttons() }
        }
    }
}
