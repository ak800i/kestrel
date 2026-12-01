package dev.kestrel.app.customization.transfer

import android.content.ContentResolver
import android.net.Uri
import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ZipExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

/**
 * The export's document (spec 22.3.8; plan 8C), which the owner picked with `ACTION_CREATE_DOCUMENT`: the plan's zip, in
 * the mode "wt", as the logs' export writes (section 13.5). When the write fails, Kestrel opens the document again in
 * that mode, which empties it, so that no part of a zip is left.
 */
internal object ExportFile {
    suspend fun write(resolver: ContentResolver, uri: Uri, plan: ExportPlan): Boolean =
        withContext(Dispatchers.IO) { write({ resolver.openOutputStream(uri, "wt") }, plan) }

    fun write(open: () -> OutputStream?, plan: ExportPlan): Boolean {
        try {
            val out = open() ?: return false
            ZipExport.write(plan, out)
            return true
        } catch (e: IOException) {
            empty(open)
        } catch (e: RuntimeException) {
            // A provider's refusal: a SecurityException, or a mode or a document that it does not support.
            empty(open)
        }
        return false
    }

    private fun empty(open: () -> OutputStream?) {
        try {
            open()?.close()
        } catch (e: IOException) {
            // The document stays as the failed write left it; the screen says that the export failed.
        } catch (e: RuntimeException) {
            // As above.
        }
    }
}
