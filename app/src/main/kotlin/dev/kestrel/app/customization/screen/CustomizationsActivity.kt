package dev.kestrel.app.customization.screen

import android.app.Activity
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.conversation.screen.ScreenGuard
import dev.kestrel.app.customization.folder.ChooseFolder
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * The Customizations screen (spec 22.3.7; plan 8C), which the conversation screen's menu opens. Not exported, with no
 * intent filter: a file reaches Kestrel only through the owner's pick here (spec 22.3.8). Its window is secured and
 * guarded by the conversation screen's one rule ([ScreenGuard]). The activity holds only what needs it: the pickers,
 * the export's document picker, the share sheet, and the conversation screen that a skill's "Run" brings to the front
 * (plan 8F); every action runs in [CustomizationsViewModel], so that a rotation stops none. Kestrel takes no
 * persistable grant for an import; the folder's grant comes from the picker of "Choose a folder" and its checks (plan
 * 8D). Kestrel's app is agent-free, so the agent can never open this screen or press its buttons (spec 22.3.4).
 */
class CustomizationsActivity : ComponentActivity() {
    private val graph by lazy { (application as KestrelApplication).graph }
    private val screen: CustomizationsViewModel by viewModels { viewModelFactory { initializer { CustomizationsViewModel(graph, applicationContext) } } }

    private val pickZip = registerForActivityResult(OpenDocument()) { uri -> uri?.let { screen.import(it, tree = false) } }
    private val pickFolder = registerForActivityResult(OpenDocumentTree()) { uri -> uri?.let { screen.import(it, tree = true) } }
    private val exportTo = registerForActivityResult(CreateDocument(ZIP)) { uri -> uri?.let(screen::export) }

    // Kestrel's folder (spec 22.4.2): the pick is checked while this screen still holds its transient grant.
    private val chooseFolderPicker = registerForActivityResult(ChooseFolder()) { pick -> screen.chooseFolder(pick) }

    // The result reaches whichever instance Android recreated meanwhile; the zips that wait are the cache's, not its.
    private val shareSheet = registerForActivityResult(StartActivityForResult()) { screen.shareReturned() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // While this screen is in front, the owner's folder is scanned every minute (spec 22.4.3; plan 8D).
        graph.folderScheduler.watch(lifecycle)
        ScreenGuard.secure(window)
        ScreenGuard.guard(window.decorView)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                screen.act { refresh() }
                screen.readyShares.collect { screen.openShare()?.let(::offer) }
            }
        }
        // A reference that the transcript opened (spec 22.2.1 item 2), once: a recreated screen keeps what the owner opened since.
        if (savedInstanceState == null) {
            val path = intent.getStringExtra(EXTRA_PATH)
            val revision = intent.getStringExtra(EXTRA_REVISION)
            if (path != null && revision != null) screen.act { openReference(path, revision) }
        }
        // "Edit" on the transcript's Suggestions card (spec 22.8.1; plan 8E), once: the suggestion goes into the editor.
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_SUGGESTION)?.let { id -> screen.act { editSuggestion(id) } }
        // "Draft it" on the transcript's skill offer (plan 8H, "Changes to the design" 15), once: the draft runs here, and
        // the Review tab shows its group or why there is none.
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_DRAFT)?.let { id -> screen.act { draftSkill(id) } }
        // The setup step "Choose Kestrel's folder" and the conversation screen's "N changes to review" open this screen.
        if (savedInstanceState == null) {
            if (intent.getBooleanExtra(EXTRA_REVIEW, false)) screen.model.select(CustomizationsTab.REVIEW)
            if (intent.getBooleanExtra(EXTRA_CHOOSE, false)) chooseFolder()
        }
        // The actions run in the view model's scope, which outlives this activity, so none of them holds it (fix 93).
        val application = applicationContext
        val actions = CustomizationsActions.of(
            screen.model,
            screen::act,
            CustomizationsPlatform(
                back = ::finish,
                share = screen::share,
                shareSkill = screen::shareSkill,
                openConversation = { ConversationActivity.showOffer(application) },
                importZip = { pickZip.launch(arrayOf(ZIP, "application/x-zip-compressed", "application/octet-stream")) },
                importFolder = { pickFolder.launch(null) },
                export = { exportTo.launch("kestrel-customizations-${LocalDate.now()}.zip") },
                chooseFolder = ::chooseFolder,
            ),
        )
        setContent {
            MaterialTheme {
                val state by screen.model.state.collectAsState()
                CustomizationsApp(state, actions)
            }
        }
    }

    // Spec 22.4.1: the picker opens at the folder in use, Documents/Kestrel or Documents.
    private fun chooseFolder() {
        lifecycleScope.launch { chooseFolderPicker.launch(screen.pickerStart()) }
    }

    // Spec 22.3.8: a read grant on the one zip for the receiver that the owner picks, and no other.
    private fun offer(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND).setType(ZIP).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        shareSheet.launch(Intent.createChooser(send, null))
    }

    companion object {
        private const val ZIP = "application/zip"
        private const val EXTRA_PATH = "path"
        private const val EXTRA_REVISION = "revision"
        private const val EXTRA_REVIEW = "review"
        private const val EXTRA_CHOOSE = "choose"

        /** The id of the suggestion whose "Edit" opened the screen (plan 8E); the id names no words. */
        internal const val EXTRA_SUGGESTION = "suggestion"

        /** The id of the skill offer whose "Draft it" opened the screen (plan 8H); the id names no words. */
        private const val EXTRA_DRAFT = "draft"

        /**
         * Opens the screen, or with [reference] (plan 8C) the file that a command used, with [review] its Review tab, and
         * with [choose] the picker of Kestrel's folder (plan 8D); an extra only opens, never changes.
         */
        internal fun open(activity: Activity, reference: GuidanceReference? = null, review: Boolean = false, choose: Boolean = false) {
            val intent = Intent(activity, CustomizationsActivity::class.java)
            reference?.let { intent.putExtra(EXTRA_PATH, it.path).putExtra(EXTRA_REVISION, it.revision) }
            if (review) intent.putExtra(EXTRA_REVIEW, true)
            if (choose) intent.putExtra(EXTRA_CHOOSE, true)
            activity.startActivity(intent)
        }

        /** The screen with suggestion [id] taken into Kestrel's editor (spec 22.8.1; plan 8E): an explicit intent that names no words. */
        internal fun editSuggestion(context: Context, id: String): Intent =
            Intent(context, CustomizationsActivity::class.java).putExtra(EXTRA_SUGGESTION, id)

        /** The screen drafting the skill of offer [id] (plan 8H): an explicit intent that names no words. */
        internal fun draftSkill(context: Context, id: String): Intent =
            Intent(context, CustomizationsActivity::class.java).putExtra(EXTRA_DRAFT, id)
    }
}
