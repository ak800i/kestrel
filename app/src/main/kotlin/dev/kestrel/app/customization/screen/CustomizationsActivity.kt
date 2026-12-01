package dev.kestrel.app.customization.screen

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.customization.transfer.ExportFile
import dev.kestrel.app.customization.transfer.PickReader
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.transfer.ExportPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate

/**
 * The Customizations screen (spec 22.3.7; plan 8C), which the conversation screen's menu opens. Not exported, with no
 * intent filter: a file reaches Kestrel only through the owner's pick here (spec 22.3.8). Its window sets `FLAG_SECURE`.
 * A pick is read while this activity holds its transient grant, and Kestrel takes no persistable grant; the export
 * writes the document that the owner picked; a share's zip goes when the share sheet returns. Kestrel's app is
 * agent-free, so the agent can never open this screen or press its buttons (spec 22.3.4).
 */
class CustomizationsActivity : ComponentActivity() {
    private val graph by lazy { (application as KestrelApplication).graph }
    private val screen: CustomizationsViewModel by viewModels { viewModelFactory { initializer { CustomizationsViewModel(graph) } } }
    private var sharing: File? = null

    private val pickZip = registerForActivityResult(OpenDocument()) { uri -> uri?.let { read(it, tree = false) } }
    private val pickFolder = registerForActivityResult(OpenDocumentTree()) { uri -> uri?.let { read(it, tree = true) } }
    private val exportTo = registerForActivityResult(CreateDocument(ZIP)) { uri -> uri?.let(::export) }
    private val shareSheet = registerForActivityResult(StartActivityForResult()) {
        sharing?.let(graph.customizationShares::delete)
        sharing = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        SecureScreen.secure(window)
        lifecycleScope.launch(graph.errors) { withContext(Dispatchers.IO) { graph.customizationShares.sweep() } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { screen.model.refresh() } }
        val actions = CustomizationsActions(
            back = ::finish,
            select = screen.model::select,
            openItem = { id -> screen.act { openItem(id) } },
            openCandidate = { id -> screen.act { openCandidate(id) } },
            newFile = screen.model::newFile,
            close = screen.model::close,
            dismiss = screen.model::dismiss,
            save = { edit -> screen.act { save(edit) } },
            undo = { item, approved -> screen.act { undo(item, approved) } },
            delete = { item, approved -> screen.act { delete(item, approved) } },
            share = { item -> lifecycleScope.launch(graph.errors) { screen.model.share(item, ::share) } },
            approve = { ref -> screen.act { approve(ref) } },
            ignore = { ref -> screen.act { ignore(ref) } },
            approveAll = { group -> screen.act { approveAll(group) } },
            dropImport = { group -> screen.act { dropImport(group) } },
            importZip = { pickZip.launch(arrayOf(ZIP, "application/x-zip-compressed", "application/octet-stream")) },
            importFolder = { pickFolder.launch(null) },
            export = { exportTo.launch("kestrel-customizations-${LocalDate.now()}.zip") },
            deleteAll = { screen.act { deleteAll() } },
        )
        setContent {
            MaterialTheme {
                val state by screen.model.state.collectAsState()
                CustomizationsApp(state, actions)
            }
        }
    }

    // Read here, while this activity holds the pick's transient grant (spec 22.3.8); the store stages what it read.
    private fun read(uri: Uri, tree: Boolean) {
        lifecycleScope.launch(graph.errors) {
            val name = withContext(Dispatchers.IO) { PickReader.name(contentResolver, uri, tree) }
            val (read, cut) = withContext(Dispatchers.IO) {
                if (tree) PickReader.folder(contentResolver, uri) else PickReader.zip(contentResolver, uri) to false
            }
            screen.model.imported(read, name, cut)
        }
    }

    private fun export(uri: Uri) {
        lifecycleScope.launch(graph.errors) { screen.model.export { plan -> ExportFile.write(contentResolver, uri, plan) } }
    }

    // Spec 22.3.8: the zip in Kestrel's cache, a read grant on it for the receiver that the owner picks, and no other.
    private suspend fun share(plan: ExportPlan, name: String): Boolean {
        val file = try {
            withContext(Dispatchers.IO) { graph.customizationShares.write(plan, name) }
        } catch (e: IOException) {
            return false
        }
        val uri = FileProvider.getUriForFile(this, packageName + ShareCache.AUTHORITY_SUFFIX, file)
        val send = Intent(Intent.ACTION_SEND).setType(ZIP).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        sharing = file
        shareSheet.launch(Intent.createChooser(send, null))
        return true
    }

    companion object {
        private const val ZIP = "application/zip"

        internal fun open(context: Context) {
            context.startActivity(Intent(context, CustomizationsActivity::class.java))
        }
    }
}
