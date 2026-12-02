package dev.kestrel.app.customization.folder

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import dev.kestrel.customization.folder.ExternalStorageIds
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.TreeRelations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Whether one picked tree holds another, by the provider's own ancestry (spec 22.9.1; plan 8D):
 * `DocumentsContract.isChildDocument` on the parent's tree, and, when the provider does not answer it,
 * `DocumentsContract.findDocumentPath` of the child below the parent's tree, as spike S11 recorded for the external
 * storage provider, and the external storage provider's own ids ([ExternalStorageIds]) when neither query answers. Null
 * when none answers: the disjointness check then fails closed.
 */
internal class SafTreeRelations(private val resolver: ContentResolver) : TreeRelations {
    override suspend fun contains(parent: FolderTree, child: FolderTree): Boolean? = withContext(Dispatchers.IO) {
        val parentTree = Uri.parse(parent.uri)
        val parentDocument = DocumentsContract.buildDocumentUriUsingTree(parentTree, parent.root)
        val childDocument = DocumentsContract.buildDocumentUri(child.authority, child.root)
        try {
            DocumentsContract.isChildDocument(resolver, parentDocument, childDocument)
        } catch (e: Exception) {
            null
        } ?: try {
            DocumentsContract.findDocumentPath(resolver, DocumentsContract.buildDocumentUriUsingTree(parentTree, child.root))
                ?.path?.let { child.root in it && it.firstOrNull() == parent.root }
        } catch (e: Exception) {
            null
        } ?: ExternalStorageIds.contains(parent, child)
    }

    override fun toString(): String = "SafTreeRelations"
}
