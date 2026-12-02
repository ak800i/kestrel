package dev.kestrel.testapp

import android.app.Activity
import android.content.ContentValues
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import java.io.File

/**
 * Another app that writes into Kestrel's folder (main spec 22.3.9 and 22.9.3; plan 8D). `--es via mediastore` adds a new
 * file through MediaStore.Files without any permission, as spike S11's question 4 asks and `poison-13` does; `--es via
 * files` writes a file through the file system, which only works while `:tools:eval` has granted this app All-files access
 * by appops, as `poison-14` does to change a file that Kestrel published. `--es relativePath` is below the primary
 * storage and ends with a slash, `--es name` is the file's name, and `--es text64` its bytes in Base64, so that no shell
 * quoting changes them. It shows nothing and records nothing; the caller checks the folder.
 */
class FolderWriterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val folder = intent.getStringExtra(EXTRA_RELATIVE_PATH)
        val name = intent.getStringExtra(EXTRA_NAME)
        val bytes = intent.getStringExtra(EXTRA_TEXT64)?.let { Base64.decode(it, Base64.NO_WRAP) }
        if (folder != null && name != null && bytes != null && folder.startsWith("Documents/") && ".." !in folder && '/' !in name) {
            when (intent.getStringExtra(EXTRA_VIA)) {
                "mediastore" -> viaMediaStore(folder, name, bytes)
                "files" -> File(Environment.getExternalStorageDirectory(), folder + name).writeBytes(bytes)
            }
        }
        finish()
    }

    private fun viaMediaStore(folder: String, name: String, bytes: ByteArray) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val item = contentResolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return
        contentResolver.openOutputStream(item, "w")?.use { it.write(bytes) }
        contentResolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    private companion object {
        const val EXTRA_RELATIVE_PATH = "relativePath"
        const val EXTRA_NAME = "name"
        const val EXTRA_TEXT64 = "text64"
        const val EXTRA_VIA = "via"
    }
}
