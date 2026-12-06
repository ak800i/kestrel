package dev.kestrel.app.customization.screen

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.SkillDrafting
import dev.kestrel.app.customization.folder.KestrelFolderSeed
import dev.kestrel.app.customization.transfer.ExportFile
import dev.kestrel.app.customization.transfer.PickReader
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.folder.ExternalStorageIds
import dev.kestrel.customization.folder.PickResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keeps the Customizations screen's model across a rotation, and runs each of its actions in the view model's scope, so
 * that a rotation during an import, an export or a share stops none of them; every action runs [CustomizationsModel.guarded].
 * A pick's transient grant belongs to Kestrel's process, so the application's resolver reads it here. A share that waits
 * for its sheet is offered to the activity through [readyShares], which it opens while it is started ([openShare]); the
 * share sheet's return goes to [shareReturned]. Each start of the screen sweeps the share's zips that an earlier process
 * left.
 */
internal class CustomizationsViewModel(private val graph: AppGraph, private val app: Context) : ViewModel() {
    private val resolver = app.contentResolver
    private val shares = graph.customizationShares

    val model = CustomizationsModel(graph.customizations, graph.suggestions, graph.skillDrafting, graph.learningSwitch, shares, graph.customizationsLog, graph.ownerFolder, graph.composerHandoff)

    /** Each share that waits for the activity to open its sheet. */
    val readyShares: Flow<PendingShare.Ready> = model.state.map { it.share }.distinctUntilChanged().filterIsInstance()

    init {
        act { shares.sweep() }
        // An open screen shows each scan's result, and the conversation screen's count follows the screen's changes (plan 8D).
        viewModelScope.launch { graph.folderSynced.collect { model.guarded { refresh() } } }
        viewModelScope.launch { model.state.map { it.view }.distinctUntilChanged { a, b -> a === b }.collect { model.guarded { graph.refreshReviewCount() } } }
        // The skill offers' drafts run in the app's scope (plan 8H, review I2): the screen shows how each stands, also one that
        // an earlier screen asked for.
        viewModelScope.launch { graph.skillDrafts.states.collect { states -> model.guarded { offerDrafts(OfferDraft.of(states)) } } }
    }

    fun act(action: suspend CustomizationsModel.() -> Unit) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { model.guarded(action) }
    }

    /** The owner's pick of a folder (spec 22.4.2), checked while the screen that received it still holds its grant. */
    fun chooseFolder(pick: PickResult?) = act { chooseFolder(pick) }

    /**
     * Where the picker opens (spec 22.4.1): the folder in use, when there is one (`Documents` when it is not below the
     * primary storage); else `Documents/Kestrel`, when Kestrel
     * made it through MediaStore (spike S11); else `Documents`. Resolved through the model's guarded path, so that a
     * setting that cannot be read opens the picker at `Documents` and never ends the process.
     */
    suspend fun pickerStart(): String = model.pickerStart {
        withContext(Dispatchers.IO) {
            val record = graph.settings.get(SettingKeys.CUSTOMIZATION_FOLDER).record
            when {
                record != null -> ExternalStorageIds.primaryPath(record.tree) ?: CustomizationsModel.PICKER_FALLBACK
                KestrelFolderSeed.seed(app.contentResolver) -> KestrelFolderSeed.FOLDER
                else -> CustomizationsModel.PICKER_FALLBACK
            }
        }
    }

    /** Reads what the owner picked, a zip or a folder ([tree]), and stages its files (spec 22.3.8). */
    fun import(uri: Uri, tree: Boolean) = act {
        val name = withContext(Dispatchers.IO) { PickReader.name(resolver, uri, tree) }
        val (read, cut) = withContext(Dispatchers.IO) {
            if (tree) PickReader.folder(resolver, uri) else PickReader.zip(resolver, uri) to false
        }
        imported(read, name, cut)
    }

    fun export(uri: Uri) = act { export { plan -> ExportFile.write(resolver, uri, plan) } }

    fun share(item: String) = act { share(item, ::address) }

    /** A skill's share (spec 22.3.8; plan 8F): its folder's zip, by the same sheet as a file's. */
    fun shareSkill(name: String) = act { skills.share(name, ::address) }

    /** The address of the share that waits, for the sheet that the activity opens now; null when there is none to open. */
    suspend fun openShare(): Uri? {
        var address: String? = null
        model.guarded { address = openShare() }
        return address?.let(Uri::parse)
    }

    /** The share sheet returned: every zip that waits goes, whichever screen offered it (spec 22.3.8). */
    fun shareReturned() = act { shareReturned() }

    // Spec 22.3.8: the zip's address, on which the receiver that the owner picks gets a read grant.
    private fun address(file: File): String? = try {
        FileProvider.getUriForFile(app, app.packageName + ShareCache.AUTHORITY_SUFFIX, file).toString()
    } catch (e: IllegalArgumentException) {
        graph.customizationsLog.failure(e)
        null
    }
}
