package dev.kestrel.app.customization.folder

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract
import dev.kestrel.customization.folder.ExternalStorageIds
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.PickResult

/**
 * Android's folder picker (`ACTION_OPEN_DOCUMENT_TREE`, spec 22.4.1; B76) with `EXTRA_INITIAL_URI` as a hint, its input
 * the folder below the primary storage where it should open (`Documents`, `Documents/Kestrel`, or an evaluation session's
 * folder), and its output the [PickResult] that the grant's checks read; null when the owner cancelled.
 */
internal class ChooseFolder : ActivityResultContract<String?, PickResult?>() {
    override fun createIntent(context: Context, input: String?): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply { input?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial(it)) } }

    override fun parseResult(resultCode: Int, intent: Intent?): PickResult? {
        val uri = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
        val tree = uri != null && DocumentsContract.isTreeUri(uri)
        return PickResults.of(uri?.toString(), tree, uri?.authority, if (tree) DocumentsContract.getTreeDocumentId(uri) else null, intent?.flags ?: 0)
    }

    companion object {
        /** The document address of [path] below the primary storage, which the picker opens at when it can. */
        fun initial(path: String): Uri = DocumentsContract.buildDocumentUri(ExternalStorageIds.AUTHORITY, ExternalStorageIds.primaryId(path))

        /** The tree's identity of [uri] when it is a tree address (`DocumentsContract.isTreeUri`); else null. */
        fun tree(uri: Uri): FolderTree? =
            if (DocumentsContract.isTreeUri(uri)) FolderTree(uri.toString(), uri.authority.orEmpty(), DocumentsContract.getTreeDocumentId(uri)) else null
    }
}

/** The pure part of [ChooseFolder]'s result: the address, the tree's identity when it is a tree, and the result's flags. */
internal object PickResults {
    fun of(uri: String?, tree: Boolean, authority: String?, root: String?, flags: Int): PickResult? {
        uri ?: return null
        val identity = if (tree && authority != null && root != null) FolderTree(uri, authority, root) else null
        return PickResult(
            uri, identity,
            read = flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
            write = flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0,
            persistable = flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0,
        )
    }
}
