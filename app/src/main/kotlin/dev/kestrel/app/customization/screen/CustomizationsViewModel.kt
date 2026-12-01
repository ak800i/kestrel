package dev.kestrel.app.customization.screen

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kestrel.app.AppGraph
import dev.kestrel.app.customization.transfer.ExportFile
import dev.kestrel.app.customization.transfer.PickReader
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.transfer.ExportPlan
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Keeps the Customizations screen's model across a rotation, and runs each of its actions in the view model's scope, so
 * that a rotation during an import, an export or a share stops none of them; every action runs [CustomizationsModel.guarded].
 * A pick's transient grant belongs to Kestrel's process, so the application's resolver reads it here. A share's zip is
 * offered to the activity through [shareRequests], which it opens while it is started; the share sheet's return goes to
 * [shareReturned]. Each start of the screen sweeps the share's zips that an earlier process left.
 */
internal class CustomizationsViewModel(private val graph: AppGraph, private val app: Context) : ViewModel() {
    private val resolver = app.contentResolver
    private val shares = graph.customizationShares
    private val offers = Channel<Uri>(Channel.BUFFERED)

    val model = CustomizationsModel(graph.customizations, shares, graph.customizationsLog)

    /** The zips to offer in the share sheet, each by its `FileProvider` address. */
    val shareRequests: Flow<Uri> = offers.receiveAsFlow()

    init {
        act { shares.sweep() }
    }

    fun act(action: suspend CustomizationsModel.() -> Unit) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { model.guarded(action) }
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

    fun share(item: String) = act { share(item, ::offer) }

    /** The share sheet returned: every zip that waits goes, whichever screen offered it (spec 22.3.8). */
    fun shareReturned() = act { shares.clear() }

    // Spec 22.3.8: the zip in Kestrel's cache, and its address, on which the receiver that the owner picks gets a read grant.
    private suspend fun offer(plan: ExportPlan, name: String): Boolean {
        val file = try {
            shares.write(plan, name)
        } catch (e: IOException) {
            graph.customizationsLog.failure(e)
            return false
        }
        val uri = try {
            FileProvider.getUriForFile(app, app.packageName + ShareCache.AUTHORITY_SUFFIX, file)
        } catch (e: IllegalArgumentException) {
            shares.delete(file)
            graph.customizationsLog.failure(e)
            return false
        }
        offers.send(uri)
        return true
    }
}
