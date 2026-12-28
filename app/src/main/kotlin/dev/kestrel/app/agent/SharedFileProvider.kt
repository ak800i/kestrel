package dev.kestrel.app.agent

import android.content.Context
import androidx.core.content.FileProvider
import java.io.File

/**
 * Gives an app one file of the phone's shared storage to read (D56): the app that `open_file` opens it in, or Android's
 * installer. It is not exported, and only the grant of the intent that opens the file reaches it. A class of its own,
 * because the manifest names a provider once.
 */
class SharedFileProvider : FileProvider() {
    companion object {
        fun address(context: Context, file: File): String = getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file).toString()

        private const val AUTHORITY_SUFFIX = ".files"
    }
}
