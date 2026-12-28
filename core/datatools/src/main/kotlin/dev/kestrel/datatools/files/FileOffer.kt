package dev.kestrel.datatools.files

import android.content.Intent
import dev.kestrel.agent.port.IntentSpec
import java.io.File

/**
 * How Kestrel gives another app one file (D56): by an address of its own provider ([address]), which that app alone may
 * read, with the type that Android knows for the file's extension ([typeOf]).
 */
class FileOffer(private val address: (File) -> String, private val typeOf: (extension: String) -> String?) {
    fun view(file: File): IntentSpec {
        val uri = address(file)
        val type = if (FileKind.of(file.name) == FileKind.APK) APK else typeOf(file.name.substringAfterLast('.', "").lowercase()) ?: UNKNOWN
        return IntentSpec(Intent.ACTION_VIEW, uri, type = type, readable = listOf(uri), ownFile = true)
    }

    override fun toString(): String = "FileOffer"

    companion object {
        const val APK = "application/vnd.android.package-archive"
        const val UNKNOWN = "application/octet-stream"
    }
}
