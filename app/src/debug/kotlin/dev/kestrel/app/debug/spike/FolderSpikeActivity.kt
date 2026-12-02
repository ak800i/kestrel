package dev.kestrel.app.debug.spike

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread

/**
 * Spike S11's picker (main spec 19; plan 8D), in debug builds only. `scripts\spike-s11.ps1` starts it with `adb shell am
 * start` and `--es label` and `--es generation`, after the hook `folder-spike -Do pick` recorded that request, because
 * Android blocks an activity that a hook would start from the background (plan 8D's amendment of 2026-12-02). Exported
 * only to callers that hold DUMP, in practice adb's shell. It opens Android's folder picker only for the request that the
 * spike's record still asks for ([FolderSpike.pending]), at the folder that the record names below the primary storage,
 * with EXTRA_INITIAL_URI, and finishes at once for any other label or generation, such as a late or forgotten request. It
 * gives the result to [FolderSpike], which takes it only while that request is still asked (review round 5, 3). The
 * result is handled off the main thread, inside the process's one lock of folders' ownership ([FolderSpike.of], the
 * hook's own instance rule), and the activity finishes only after it, so that the pick's transient grant is still held
 * while the spike persists it.
 */
class FolderSpikeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val asked = FolderSpike.of(this).pending(label(), generation()) ?: return finish()
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(FolderSpike.EXTERNAL, "primary:${asked.initial}"))
        startActivityForResult(pick, REQUEST)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val label = label()
        val generation = generation()
        val result = if (resultCode == RESULT_OK) data else null
        thread(name = "folder-spike-picked") {
            try {
                runBlocking {
                    val spike = FolderSpike.of(this@FolderSpikeActivity)
                    val readOnly = spike.pending(label, generation)?.readOnly ?: false
                    spike.picked(label, generation, result, readOnly)
                }
            } finally {
                runOnUiThread { finish() }
            }
        }
    }

    private fun label(): String = intent.getStringExtra(EXTRA_LABEL).orEmpty()

    private fun generation(): String = intent.getStringExtra(EXTRA_GENERATION).orEmpty()

    companion object {
        const val EXTRA_LABEL = "label"
        const val EXTRA_GENERATION = "generation"
        private const val REQUEST = 11
    }
}
