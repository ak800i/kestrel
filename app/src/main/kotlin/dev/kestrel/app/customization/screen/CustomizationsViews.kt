package dev.kestrel.app.customization.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.app.conversation.markdown.MarkdownView
import dev.kestrel.app.conversation.screen.GuardWindow
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.format.FrontMatter
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.review.DiffKind
import dev.kestrel.customization.store.CandidateRef
import dev.kestrel.customization.store.CandidateReview
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.OwnEdit

/** What only the activity can do for the screen: leave it, open Android's pickers (the folder's own picker too), and offer a file's share. */
internal class CustomizationsPlatform(
    val back: () -> Unit,
    val share: (item: String) -> Unit,
    val importZip: () -> Unit,
    val importFolder: () -> Unit,
    val export: () -> Unit,
    val chooseFolder: () -> Unit,
)

/** What the screen's buttons do; [of] is their one binding to the model and to the activity's [CustomizationsPlatform]. */
internal class CustomizationsActions(
    val back: () -> Unit,
    val select: (CustomizationsTab) -> Unit,
    val openItem: (String) -> Unit,
    val openCandidate: (String) -> Unit,
    val newFile: () -> Unit,
    val close: () -> Unit,
    val dismiss: () -> Unit,
    val edit: (DraftKey, Draft) -> Unit,
    val save: (OwnEdit) -> Unit,
    val undo: (item: String, approved: String) -> Unit,
    val delete: (item: String, approved: String?) -> Unit,
    val share: (item: String) -> Unit,
    val approve: (CandidateRef) -> Unit,
    val ignore: (CandidateRef) -> Unit,
    val approveAll: (ReviewGroup) -> Unit,
    val dropImport: (ReviewGroup) -> Unit,
    val importZip: () -> Unit,
    val importFolder: () -> Unit,
    val export: () -> Unit,
    val chooseFolder: () -> Unit,
    val deleteAll: () -> Unit,
    val draftEntry: (EntryKey, String?) -> Unit,
    val addEntry: (file: String, text: String, draft: EntryKey) -> Unit,
    val changeEntry: (path: String, entry: String, text: String, draft: EntryKey) -> Unit,
    val removeEntry: (path: String, entry: String) -> Unit,
    val newMemoryFile: (name: String) -> Unit,
    val acceptSuggestion: (String) -> Unit,
    val editSuggestion: (String) -> Unit,
    val rejectSuggestion: (String) -> Unit,
) {
    companion object {
        /**
         * The screen's buttons bound to [model]: what changes the store runs through [act], which runs it guarded in a scope
         * that outlives the composition (the activity's view model's), what only moves the screen runs at once, and the
         * rest goes to [platform].
         */
        fun of(model: CustomizationsModel, act: (suspend CustomizationsModel.() -> Unit) -> Unit, platform: CustomizationsPlatform) = CustomizationsActions(
            back = platform.back,
            select = model::select,
            openItem = { id -> act { openItem(id) } },
            openCandidate = { id -> act { openCandidate(id) } },
            newFile = model::newFile,
            close = model::close,
            dismiss = model::dismiss,
            edit = model::edit,
            save = { edit -> act { save(edit) } },
            undo = { item, approved -> act { undo(item, approved) } },
            delete = { item, approved -> act { delete(item, approved) } },
            share = platform.share,
            approve = { ref -> act { approve(ref) } },
            ignore = { ref -> act { ignore(ref) } },
            approveAll = { group -> act { approveAll(group) } },
            dropImport = { group -> act { dropImport(group) } },
            importZip = platform.importZip,
            importFolder = platform.importFolder,
            export = platform.export,
            chooseFolder = platform.chooseFolder,
            deleteAll = { act { deleteAll() } },
            draftEntry = model::draftEntry,
            addEntry = { file, text, key -> act { addEntry(file, text, key) } },
            changeEntry = { path, entry, text, key -> act { changeEntry(path, entry, text, key) } },
            removeEntry = { path, entry -> act { removeEntry(path, entry) } },
            newMemoryFile = model::newMemoryFile,
            acceptSuggestion = { id -> act { accept(id) } },
            editSuggestion = { id -> act { editSuggestion(id) } },
            rejectSuggestion = { id -> act { reject(id) } },
        )
    }
}

/**
 * The Customizations screen (spec 22.3.7): "Import" and "Export", and the folder's line (plan 8D), above the tabs Instructions,
 * Memory (plan 8E) and Review (the Skills tab arrives with its domain), the open item or candidate over its list, and
 * the last message. A file's text shows rendered with plan 8B's renderer, whose links open nothing here, and as source in
 * a monospace font. Back over an open
 * file returns to the list, as Back over a past conversation does on the conversation screen; its unsaved edit stays.
 */
@Composable
internal fun CustomizationsApp(state: CustomizationsState, actions: CustomizationsActions) {
    BackHandler(enabled = state.open != null, onBack = actions.close)
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = actions.back) { Text(stringResource(R.string.customizations_back)) }
            Text(stringResource(R.string.customizations_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = actions.importZip) { Text(stringResource(R.string.customizations_import_zip)) }
            OutlinedButton(onClick = actions.importFolder) { Text(stringResource(R.string.customizations_import_folder)) }
            OutlinedButton(onClick = actions.export) { Text(stringResource(R.string.customizations_export)) }
        }
        FolderLine(state.folder, actions.chooseFolder)
        PrimaryTabRow(selectedTabIndex = state.tab.ordinal) {
            Tab(state.tab == CustomizationsTab.INSTRUCTIONS, onClick = { actions.select(CustomizationsTab.INSTRUCTIONS) }, text = {
                Text(stringResource(R.string.customizations_instructions))
            })
            Tab(state.tab == CustomizationsTab.MEMORY, onClick = { actions.select(CustomizationsTab.MEMORY) }, text = {
                Text(stringResource(R.string.customizations_tab_memory))
            })
            Tab(state.tab == CustomizationsTab.REVIEW, onClick = { actions.select(CustomizationsTab.REVIEW) }, text = {
                Text(stringResource(R.string.customizations_review, (state.view?.pending?.size ?: 0) + state.suggestions.size))
            })
        }
        state.message?.let { message ->
            Card(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = actions.dismiss) { Text(stringResource(R.string.customizations_ok)) }
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (val open = state.open) {
                null -> when (state.tab) {
                    CustomizationsTab.INSTRUCTIONS -> InstructionsList(state, actions)
                    CustomizationsTab.MEMORY -> MemoryTab(state, actions)
                    CustomizationsTab.REVIEW -> ReviewList(state, actions)
                }
                is OpenPart.Item -> ItemPage(open, state.drafts, actions)
                is OpenPart.Candidate -> CandidatePage(open.review, actions)
                OpenPart.NewFile -> {
                    TextButton(onClick = actions.close) { Text(stringResource(R.string.customizations_all_files)) }
                    Editor(item = null, path = Layout.INSTRUCTIONS, text = "", base = null, drafts = state.drafts, actions = actions)
                }
            }
        }
    }
}

@Composable
private fun InstructionsList(state: CustomizationsState, actions: CustomizationsActions) {
    val view = state.view ?: run {
        Text(stringResource(R.string.customizations_loading), style = MaterialTheme.typography.bodyMedium)
        return
    }
    if (view.unreadable > 0) Text(CustomizationTexts.unreadable(view.unreadable), style = MaterialTheme.typography.bodyMedium)
    // The Instructions tab lists the instructions files; the memory has a tab of its own (plan 8E, Task 12).
    val files = view.items.filter { it.kind == ItemKind.INSTRUCTIONS }
    if (files.isEmpty()) Text(stringResource(R.string.customizations_none), style = MaterialTheme.typography.bodyMedium)
    for (item in files) {
        Card(onClick = { actions.openItem(item.id) }, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(CustomizationTexts.title(item), style = MaterialTheme.typography.titleSmall)
                Text(item.path, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                Text(CustomizationTexts.use(item.read), style = MaterialTheme.typography.bodyMedium)
                if (item.private) Text(CustomizationTexts.PRIVATE, style = MaterialTheme.typography.bodySmall)
                state.folder.holdings[item.id]?.takeIf { state.folder.state != FolderState.NONE }?.let {
                    Text(CustomizationTexts.holding(it, item.path), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    NotUsedList(state.folder)
    Button(onClick = actions.newFile) { Text(stringResource(R.string.customizations_new_file)) }
    DeleteAll(actions)
}

@Composable
private fun ItemPage(open: OpenPart.Item, drafts: Map<DraftKey, Draft>, actions: CustomizationsActions) {
    val item = open.summary
    var deleting by rememberSaveable(item.id) { mutableStateOf(false) }
    TextButton(onClick = actions.close) { Text(stringResource(R.string.customizations_all_files)) }
    Text(CustomizationTexts.title(item), style = MaterialTheme.typography.titleMedium)
    Text(CustomizationTexts.use(item.read), style = MaterialTheme.typography.bodyMedium)
    if (item.private) Text(CustomizationTexts.PRIVATE, style = MaterialTheme.typography.bodySmall)
    val text = open.detail.text
    if (text == null) {
        Text(CustomizationTexts.NOT_TEXT)
    } else {
        Rendered(text)
        Editor(item.id, item.path, text, item.approved, drafts, actions)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val approved = item.approved
        if (item.canUndo && approved != null) OutlinedButton(onClick = { actions.undo(item.id, approved) }) { Text(stringResource(R.string.customizations_undo)) }
        OutlinedButton(onClick = { actions.share(item.id) }) { Text(stringResource(R.string.customizations_share)) }
        OutlinedButton(onClick = { deleting = true }) { Text(stringResource(R.string.customizations_delete)) }
    }
    if (deleting) {
        Confirm(CustomizationTexts.deleteQuestion(CustomizationTexts.title(item)), stringResource(R.string.customizations_delete), onConfirm = {
            deleting = false
            actions.delete(item.id, item.approved)
        }) { deleting = false }
    }
}

// The owner's editor (spec 22.3.4): its save is approved at once, against the approved revision that it showed ([base]).
// The file's unsaved text has one home, the model's draft, which outlives the editor and a rotation and never enters the
// saved state's Bundle, which Android writes outside Kestrel's encrypted store. The fields keep a copy of the draft while
// they are composed, made from it, because a text field must take each change at once (Compose's rule for text fields),
// and they give the model every change.
@Composable
private fun Editor(item: String?, path: String, text: String, base: String?, drafts: Map<DraftKey, Draft>, actions: CustomizationsActions) {
    val key = DraftKey(item, base)
    var draft by remember(key) { mutableStateOf(drafts[key] ?: Draft(path, text)) }
    fun change(next: Draft) {
        draft = next
        actions.edit(key, next)
    }
    val monospace = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace)
    OutlinedTextField(draft.path, { change(draft.copy(path = it)) }, Modifier.fillMaxWidth(), label = {
        Text(stringResource(R.string.customizations_path))
    }, singleLine = true, textStyle = monospace)
    OutlinedTextField(draft.text, { change(draft.copy(text = it)) }, Modifier.fillMaxWidth(), label = {
        Text(stringResource(R.string.customizations_text))
    }, textStyle = monospace, minLines = 6)
    Button(onClick = { actions.save(OwnEdit(item, draft.path, draft.text, base)) }, enabled = item == null || draft.text != text || draft.path != path) {
        Text(stringResource(R.string.customizations_save))
    }
}

@Composable
private fun ReviewList(state: CustomizationsState, actions: CustomizationsActions) {
    if (state.groups.isEmpty() && state.suggestions.isEmpty()) Text(stringResource(R.string.customizations_review_none), style = MaterialTheme.typography.bodyMedium)
    // Spec 22.3.7: the learning loop's suggestions come first, before the candidates' groups (plan 8E).
    if (state.suggestions.isNotEmpty()) SuggestionList(state.suggestions, actions.acceptSuggestion, actions.editSuggestion, actions.rejectSuggestion)
    for (group in state.groups) {
        Text(group.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
        for (candidate in group.candidates) {
            Card(onClick = { actions.openCandidate(candidate.id) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(candidate.path, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                    if (candidate.item == null) Text(CustomizationTexts.NEW_FILE, style = MaterialTheme.typography.bodySmall)
                    CustomizationTexts.candidate(candidate)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (!candidate.gate.passes) Text(CustomizationTexts.gate(candidate.gate), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (group.importId != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { actions.approveAll(group) }) { Text(stringResource(R.string.customizations_approve_all)) }
                OutlinedButton(onClick = { actions.dropImport(group) }) { Text(stringResource(R.string.customizations_drop_import)) }
            }
        }
    }
}

// Spec 22.3.4: what Kestrel noticed, how it would use the file, its diff against its base or its source, and one tap.
// The file's path is where an approval puts it: its item's path now, which a rename since the import changed.
@Composable
private fun CandidatePage(review: CandidateReview, actions: CustomizationsActions) {
    var shown by rememberSaveable(review.candidate.id) { mutableStateOf(CandidateView.CHANGES) }
    TextButton(onClick = actions.close) { Text(stringResource(R.string.customizations_all_files)) }
    Text(review.path, style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace)
    if (review.path != review.candidate.path) Text(CustomizationTexts.RENAMED, style = MaterialTheme.typography.bodySmall)
    Text(CustomizationTexts.group(review.candidate.origin, 1), style = MaterialTheme.typography.bodySmall)
    CustomizationTexts.candidate(review.candidate)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    Text(CustomizationTexts.NOTICED, style = MaterialTheme.typography.titleSmall)
    for (notice in review.notices) Text("• " + CustomizationTexts.notice(notice), style = MaterialTheme.typography.bodyMedium)
    Text(CustomizationTexts.use(review.read), style = MaterialTheme.typography.bodyMedium)
    if (!review.fits) Text(CustomizationTexts.DOES_NOT_FIT, style = MaterialTheme.typography.bodyMedium)
    if (review.baseOutdated) Text(CustomizationTexts.BASE_OUTDATED, style = MaterialTheme.typography.bodyMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { shown = CandidateView.CHANGES }, enabled = shown != CandidateView.CHANGES) { Text(stringResource(R.string.customizations_changes)) }
        TextButton(onClick = { shown = CandidateView.RENDERED }, enabled = shown != CandidateView.RENDERED) { Text(stringResource(R.string.customizations_rendered)) }
        TextButton(onClick = { shown = CandidateView.SOURCE }, enabled = shown != CandidateView.SOURCE) { Text(stringResource(R.string.customizations_source)) }
    }
    val text = review.text
    when {
        text == null -> Text(CustomizationTexts.NOT_TEXT)
        shown == CandidateView.RENDERED -> Rendered(text)
        shown == CandidateView.SOURCE -> Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        else -> for (line in review.diff) {
            val (mark, color) = when (line.kind) {
                DiffKind.ADDED -> "+ " to MaterialTheme.colorScheme.primary
                DiffKind.REMOVED -> "- " to MaterialTheme.colorScheme.error
                DiffKind.SAME -> "  " to MaterialTheme.colorScheme.onSurface
            }
            Text(mark + line.text, color = color, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { actions.approve(review.ref) }) { Text(stringResource(R.string.customizations_approve)) }
        OutlinedButton(onClick = { actions.ignore(review.ref) }) { Text(stringResource(R.string.customizations_ignore)) }
    }
}

// What the review shows of a candidate (spec 22.3.4): its diff against its base, its rendered text or its source.
private enum class CandidateView { CHANGES, RENDERED, SOURCE }

// Spec 22.3.7 (plan 8C): a file's text without its front matter, rendered by plan 8B's renderer, which draws no image and
// fetches nothing. A link opens nothing here: the file may have come from an import (spec 22.3.4).
@Composable
private fun Rendered(text: String) {
    val blocks = remember(text) { MarkdownBlocks.parse(FrontMatter.read(text).body) }
    Card(Modifier.fillMaxWidth()) { MarkdownView(blocks, onLink = {}, modifier = Modifier.padding(12.dp)) }
}

// Spec 22.3.8: "Delete all customizations" asks once.
@Composable
private fun DeleteAll(actions: CustomizationsActions) {
    var asking by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { asking = true }, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.customizations_delete_all)) }
    if (asking) {
        Confirm(CustomizationTexts.DELETE_ALL_QUESTION, stringResource(R.string.customizations_delete_all_confirm), onConfirm = {
            asking = false
            actions.deleteAll()
        }) { asking = false }
    }
}

@Composable
private fun Confirm(question: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            GuardWindow()
            Text(question)
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.customizations_cancel)) } },
    )
}
