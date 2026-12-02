package dev.kestrel.app.customization.folder

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import dev.kestrel.customization.folder.FolderReadme
import java.io.IOException

/**
 * Kestrel's folder made for the owner (spec 22.4.1; spike S11 (1); plan 8D): Kestrel adds its README to
 * `Documents/Kestrel/` through `MediaStore.Files`, which needs no permission, so that the picker opens there and the
 * owner only taps "Use this folder" and "Allow". The MediaStore item gives no access to the folder, and Kestrel never uses
 * it afterwards: the folder's access comes from the picker alone. When the folder exists already, MediaStore names the new
 * README another way; Kestrel then deletes the item that it just made, its own, which is in no folder that it was granted.
 * Every failure of MediaStore's, from the first query to the deletion of Kestrel's own item, answers that the folder was
 * not made, or is there, and never ends the process (plan 8D, the fix round after Task 9, F).
 */
internal object KestrelFolderSeed {
    const val FOLDER = "Documents/Kestrel"
    private const val NAME = "README.md"
    private const val MARKDOWN = "text/markdown"

    /** True when `Documents/Kestrel/` is there now. */
    fun seed(resolver: ContentResolver): Boolean = seed(MediaStoreSeed(resolver))

    fun <T : Any> seed(media: SeedMedia<T>): Boolean {
        val item = attempt {
            if (media.has(FOLDER, NAME)) return true
            media.insert(FOLDER, NAME, MARKDOWN)
        } ?: return false
        val made = attempt {
            media.write(item, FolderReadme.TEXT.encodeToByteArray())
            media.publish(item)
            true
        } ?: false
        if (!made || attempt { media.name(item) } != NAME) attempt { media.delete(item) }
        return made
    }

    // MediaStore's failures: an IOException of a stream, and the RuntimeExceptions of a provider that refuses.
    private inline fun <R> attempt(block: () -> R?): R? = try {
        block()
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null
    }
}

/** What [KestrelFolderSeed] asks of MediaStore, so that its handling of each failure is tested on the JVM. */
internal interface SeedMedia<T : Any> {
    /** Whether [folder] holds a file [name] that MediaStore knows. */
    fun has(folder: String, name: String): Boolean

    /** A new pending item [name] in [folder], or null when MediaStore made none. */
    fun insert(folder: String, name: String, mime: String): T?

    /** Writes [bytes] into [item] whole, or throws. */
    fun write(item: T, bytes: ByteArray)

    /** Ends [item]'s pending state, so that the file shows. */
    fun publish(item: T)

    /** The name that MediaStore gave [item]. */
    fun name(item: T): String?

    fun delete(item: T)
}

private class MediaStoreSeed(private val resolver: ContentResolver) : SeedMedia<Uri> {
    private val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    override fun has(folder: String, name: String): Boolean = resolver.query(
        files, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
        arrayOf("$folder/", name), null,
    )?.use { it.count > 0 } ?: false

    override fun insert(folder: String, name: String, mime: String): Uri? = resolver.insert(
        files,
        ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        },
    )

    override fun write(item: Uri, bytes: ByteArray) {
        (resolver.openOutputStream(item, "w") ?: throw IOException("MediaStore gave no stream")).use { it.write(bytes) }
    }

    override fun publish(item: Uri) {
        resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    override fun name(item: Uri): String? =
        resolver.query(item, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    override fun delete(item: Uri) {
        resolver.delete(item, null, null)
    }
}
