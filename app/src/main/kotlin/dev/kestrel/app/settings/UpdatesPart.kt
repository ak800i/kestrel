package dev.kestrel.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.app.clockForm
import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.app.conversation.markdown.MarkdownView
import dev.kestrel.app.conversation.markdown.askedLinks
import dev.kestrel.app.conversation.markdown.openInBrowser
import dev.kestrel.app.dateAndTime
import dev.kestrel.app.update.Release
import dev.kestrel.app.update.UpdateProblem
import dev.kestrel.app.update.UpdateTexts
import dev.kestrel.app.update.UpdateWork
import dev.kestrel.app.update.UpdatesView
import dev.kestrel.commands.text.ByteSize
import dev.kestrel.voice.models.DownloadFailure
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * Kestrel's updates on the About page (spec 15, D57): the last check and its result, the button for a check now and the
 * switch of the daily one, a newer release with what the owner can do about it, and the notes of the installed one.
 * [onAllowInstaller] opens Android's page where the owner lets Kestrel open the installer ([installerAllowed]).
 */
@Composable
internal fun UpdatesPart(data: SettingsData, installerAllowed: Boolean, onAllowInstaller: () -> Unit) {
    val stored by data.updates.collectAsState(initial = null)
    val updates = stored ?: return
    val scope = rememberCoroutineScope()
    SectionTitle(stringResource(R.string.updates_title))
    if (!updates.updatable) {
        Text(UpdateTexts.OTHER_BUILD)
        return
    }
    Text(lastCheck(updates))
    updates.offer?.let { Offer(it, updates, data, installerAllowed, onAllowInstaller) }
    OutlinedButton(
        onClick = { scope.launch { data.checkForUpdates() } },
        modifier = Modifier.padding(top = 8.dp),
        enabled = !updates.checking && updates.work !is UpdateWork.Downloading,
    ) { Text(stringResource(if (updates.checking) R.string.updates_checking else R.string.updates_check)) }
    OptionSwitch(R.string.updates_automatic, R.string.updates_automatic_detail, updates.automatic) { on ->
        // At once, so that the write is queued also when the owner leaves the page right after the tap.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { data.setAutomaticUpdates(on) }
    }
    updates.news?.let { Notes(it) }
}

@Composable
private fun lastCheck(updates: UpdatesView): String {
    val last = updates.last ?: return stringResource(R.string.updates_never)
    val offer = updates.offer
    val result = UpdateTexts.outcome(last.outcome) ?: when {
        offer == null -> UpdateTexts.UP_TO_DATE
        offer.file == null -> UpdateTexts.noFile(offer.version)
        else -> UpdateTexts.available(offer.version)
    }
    return stringResource(R.string.updates_last, LocalContext.current.clockForm.dateAndTime(last.at), result)
}

@Composable
private fun Offer(release: Release, updates: UpdatesView, data: SettingsData, installerAllowed: Boolean, onAllowInstaller: () -> Unit) {
    val file = release.file ?: return
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.updates_offer, release.version, ByteSize.text(file.size)), style = MaterialTheme.typography.titleMedium)
            if (updates.skipped) Text(stringResource(R.string.updates_skipped))
            Notes(release)
            Work(updates, data, installerAllowed, onAllowInstaller)
        }
    }
}

@Composable
private fun Work(updates: UpdatesView, data: SettingsData, installerAllowed: Boolean, onAllowInstaller: () -> Unit) {
    val scope = rememberCoroutineScope()
    val running = updates.work is UpdateWork.Downloading
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }
    val work = updates.work
    if (work is UpdateWork.Downloading) {
        Text(stringResource(R.string.updates_progress, ByteSize.text(work.doneBytes), ByteSize.text(work.totalBytes)))
        LinearProgressIndicator(progress = { work.doneBytes.toFloat() / work.totalBytes }, modifier = Modifier.fillMaxWidth())
        Button(onClick = data::cancelUpdate) { Text(stringResource(R.string.updates_cancel)) }
        return
    }
    // What the owner did on Android's page, or a task that has ended, no longer holds the update back.
    val problem = (work as? UpdateWork.Stopped)?.problem
        .takeUnless { (it == UpdateProblem.InstallerClosed && installerAllowed) || it == UpdateProblem.TaskRuns }
    when {
        updates.taskRuns -> Text(UpdateTexts.TASK_RUNS)
        problem != null -> Text(UpdateTexts.problem(problem))
        work == UpdateWork.Ready -> Text(stringResource(R.string.updates_ready))
    }
    val metered = (problem as? UpdateProblem.Download)?.failure is DownloadFailure.MeteredNetwork
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (problem == UpdateProblem.InstallerClosed) {
            Button(onClick = onAllowInstaller) { Text(stringResource(R.string.updates_allow)) }
        } else {
            val label = when {
                metered -> R.string.updates_use_data
                work == UpdateWork.Ready -> R.string.updates_install
                else -> R.string.updates_update
            }
            Button(onClick = { data.startUpdate(mobileData = metered) }, enabled = !updates.taskRuns) { Text(stringResource(label)) }
        }
        if (!updates.skipped) {
            OutlinedButton(onClick = { scope.launch(start = CoroutineStart.UNDISPATCHED) { data.skipUpdate() } }) { Text(stringResource(R.string.updates_skip)) }
        }
    }
}

/** A release's notes behind a tap, drawn as the conversation's Markdown is; a link asks before a browser opens it, as there. */
@Composable
private fun Notes(release: Release) {
    if (release.notes.isBlank()) return
    var open by rememberSaveable(release.version) { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) {
        Text(if (open) stringResource(R.string.updates_new_hide) else stringResource(R.string.updates_new, release.version))
    }
    val context = LocalContext.current
    if (open) MarkdownView(remember(release.notes) { MarkdownBlocks.parse(release.notes) }, askedLinks { address -> openInBrowser(context, address) })
}
