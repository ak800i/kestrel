package dev.kestrel.app.customization.folder

import android.content.ContentResolver
import android.content.ContentValues
import android.provider.MediaStore
import dev.kestrel.customization.folder.FolderReadme
import java.io.IOException

/**
 * Kestrel's folder made for the owner (spec 22.4.1; spike S11 (1); plan 8D): Kestrel adds its README to
 * `Documents/Kestrel/` through `MediaStore.Files`, which needs no permission, so that the picker opens there and the
 * owner only taps "Use this folder" and "Allow". The MediaStore item gives no access to the folder, and Kestrel never uses
 * it afterwards: the folder's access comes from the picker alone. When the folder exists already, MediaStore names the new
 * README another way; Kestrel then deletes the item that it just made, its own, which is in no folder that it was granted.
 */
internal object KestrelFolderSeed {
    const val FOLDER = "Documents/Kestrel"
    private const val NAME = "README.md"

    /** True when `Documents/Kestrel/` is there now. */
    fun seed(resolver: ContentResolver): Boolean {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val mine = resolver.query(
            files, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
            arrayOf("$FOLDER/", NAME), null,
        )?.use { it.count > 0 } ?: false
        if (mine) return true
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, NAME)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$FOLDER/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val item = try {
            resolver.insert(files, values)
        } catch (e: RuntimeException) {
            null
        } ?: return false
        return try {
            val written = resolver.openOutputStream(item, "w")?.use { it.write(FolderReadme.TEXT.encodeToByteArray()) } != null
            if (!written) {
                resolver.delete(item, null, null)
                return false
            }
            resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val name = resolver.query(item, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            if (name != NAME) resolver.delete(item, null, null)
            true
        } catch (e: IOException) {
            resolver.delete(item, null, null)
            false
        } catch (e: RuntimeException) {
            resolver.delete(item, null, null)
            false
        }
    }
}
