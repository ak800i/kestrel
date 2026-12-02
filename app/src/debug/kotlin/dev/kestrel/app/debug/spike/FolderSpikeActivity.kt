package dev.kestrel.app.debug.spike

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread

/**
 * Spike S11's picker (main spec 19; plan 8D), in debug builds only: it opens Android's folder picker at the folder that
 * `--es initial` names below the primary storage, with EXTRA_INITIAL_URI, and gives the result to [FolderSpike], which
 * records it under `--es label` only while that label's record still asks for `--es generation` (review round 5, 3). Not
 * exported: only Kestrel's own hook starts it. The result is handled off the main thread, inside the process's one lock
 * of folders' ownership ([FolderSpike.of], the hook's own instance rule), and the activity finishes only after it, so
 * that the pick's transient grant is still held while the spike persists it.
 */
class FolderSpikeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val initial = intent.getStringExtra(EXTRA_INITIAL) ?: return finish()
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(FolderSpike.EXTERNAL, "primary:$initial"))
        startActivityForResult(pick, REQUEST)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val label = intent.getStringExtra(EXTRA_LABEL).orEmpty()
        val generation = intent.getStringExtra(EXTRA_GENERATION).orEmpty()
        val readOnly = intent.getBooleanExtra(EXTRA_READ_ONLY, false)
        val result = if (resultCode == RESULT_OK) data else null
        thread(name = "folder-spike-picked") {
            try {
                runBlocking { FolderSpike.of(this@FolderSpikeActivity).picked(label, generation, result, readOnly) }
            } finally {
                runOnUiThread { finish() }
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL = "initial"
        const val EXTRA_LABEL = "label"
        const val EXTRA_GENERATION = "generation"
        const val EXTRA_READ_ONLY = "readOnly"
        private const val REQUEST = 11
    }
}
