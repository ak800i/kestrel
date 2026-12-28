package dev.kestrel.datatools.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings

/**
 * Android's two special accesses that the file tools need (D56): All-files access, and opening the installer for an APK.
 * Android alone holds them, so Kestrel stores neither and asks anew each time. Only the settings page "All files access"
 * opens Android's pages for them, at the owner's tap.
 */
class FileAccess(private val context: Context) {
    fun allFiles(): Boolean = Environment.isExternalStorageManager()

    fun installer(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun allFilesPage(): Intent = page(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)

    fun installerPage(): Intent = page(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)

    private fun page(action: String) = Intent(action, Uri.fromParts("package", context.packageName, null))

    override fun toString(): String = "FileAccess"
}
