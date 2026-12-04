package dev.kestrel.app.customization.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.skills.SkillFolder
import dev.kestrel.customization.skills.SkillFolderFile

/**
 * The Skills tab (spec 22.3.7; plan 8F, Task 7): each skill folder with its name, description, version and lock, by
 * name; a folder that Kestrel does not use says why, and a routine's alone says what to say. Each change goes through
 * [SkillsPart].
 */
@Composable
internal fun SkillsTab(state: CustomizationsState, actions: CustomizationsActions) {
    if (state.skills.isEmpty()) Text(CustomizationTexts.NO_SKILLS, style = MaterialTheme.typography.bodyMedium)
    for (skill in state.skills) {
        Card(onClick = { actions.openSkill(skill.name) }, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Heading(skill, MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/**
 * A skill folder over the tab's list (spec 22.3.7, 22.3.8 and 22.6.1): its files, each with its state and lock, which open
 * in Kestrel's item view and editor; its routine's phrasings and readable steps; "Run" for a skill that the owner may
 * start, "Share", and "Delete", which asks once.
 */
@Composable
internal fun SkillPage(skill: SkillFolder, actions: CustomizationsActions) {
    var deleting by rememberSaveable(skill.name) { mutableStateOf(false) }
    TextButton(onClick = actions.close) { Text(stringResource(R.string.customizations_all_files)) }
    Heading(skill, MaterialTheme.typography.titleMedium)
    val folder = Layout.SKILLS + skill.name + "/"
    for (file in skill.files) FileRow(file, folder, skill, actions)
    skill.routine?.let { routine ->
        Text(routine.name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
        if (routine.phrasings.isNotEmpty()) Text(CustomizationTexts.say(routine.phrasings), style = MaterialTheme.typography.bodyMedium)
        routine.notUsed?.let { Text("Not used: " + CustomizationTexts.routineProblem(it), style = MaterialTheme.typography.bodyMedium) }
        if (routine.steps.isNotEmpty()) Text(CustomizationTexts.ROUTINE_STEPS, style = MaterialTheme.typography.bodySmall)
        routine.steps.forEachIndexed { index, step -> Text("${index + 1}. $step", style = MaterialTheme.typography.bodyMedium) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (SkillsPart.runnable(skill)) Button(onClick = { actions.runSkill(skill.name) }) { Text(stringResource(R.string.customizations_run)) }
        OutlinedButton(onClick = { actions.shareSkill(skill.name) }) { Text(stringResource(R.string.customizations_share)) }
        OutlinedButton(onClick = { deleting = true }) { Text(stringResource(R.string.customizations_delete)) }
    }
    if (deleting) {
        Confirm(CustomizationTexts.deleteSkillQuestion(skill.name), stringResource(R.string.customizations_delete), onConfirm = {
            deleting = false
            actions.deleteSkill(skill.name)
        }) { deleting = false }
    }
}

// A folder's name, lock, description, version and why Kestrel does not use its SKILL.md, as the list and the page show it.
@Composable
private fun Heading(skill: SkillFolder, title: TextStyle) {
    val locked = skill.files.any { it.private }
    Text((if (locked) "🔒 " else "") + skill.name, style = title)
    skill.head?.let { head ->
        Text(head.description, style = MaterialTheme.typography.bodyMedium)
        head.version?.let { Text(CustomizationTexts.version(it), style = MaterialTheme.typography.bodySmall) }
    }
    skill.notUsed?.let { Text("Not used: " + CustomizationTexts.notUsed(it), style = MaterialTheme.typography.bodyMedium) }
    if (skill.head == null && skill.notUsed == null) {
        skill.routine?.phrasings?.takeIf { it.isNotEmpty() }?.let { Text(CustomizationTexts.say(it), style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun FileRow(file: SkillFolderFile, folder: String, skill: SkillFolder, actions: CustomizationsActions) {
    Card(onClick = { actions.openItem(file.item) }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(file.path.removePrefix(folder), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
            Text(CustomizationTexts.fileState(file, skill), style = MaterialTheme.typography.bodySmall)
            if (file.private) Text("🔒 " + CustomizationTexts.PRIVATE, style = MaterialTheme.typography.labelSmall)
        }
    }
}
