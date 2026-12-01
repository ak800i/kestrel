package dev.kestrel.app.customization.transfer

import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ZipExport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.random.Random

/**
 * The share's zips in Kestrel's cache (spec 22.3.8; plan 8C), in [folder], which only a `FileProvider` that is not
 * exported serves, with a read grant for the receiver that the owner picks. Only this class writes the folder, and the
 * owner has one share sheet open at a time, so the folder itself is the state of what waits: no screen has to remember
 * a zip, and a screen that Android recreated meanwhile deletes it as well. A zip goes when the share sheet returns
 * ([clear]), when "Delete all customizations" runs ([clear]), an hour after [write] in [scope], which lives as long as
 * Kestrel's process, and else, after a process that ended before that hour, at the next [sweep] (each start of Kestrel
 * and of the Customizations screen). Each zip's time is [clock]'s, so that the sweep reads no clock of the file system.
 * The files are read and written on [io].
 */
internal class ShareCache(
    private val folder: File,
    private val clock: () -> Long,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Writes [plan]'s zip, named after [name], and deletes it after an hour unless the share's return deleted it first. */
    suspend fun write(plan: ExportPlan, name: String): File {
        val file = withContext(io) {
            folder.mkdirs()
            val file = File(folder, "$name-%08x.zip".format(Random.nextInt()))
            try {
                file.outputStream().use { ZipExport.write(plan, it) }
                file.setLastModified(clock())
            } catch (e: IOException) {
                file.delete()
                throw e
            }
            file
        }
        scope.launch {
            delay(HOUR_MILLIS)
            delete(file)
        }
        return file
    }

    suspend fun delete(file: File) {
        withContext(io) { if (file.parentFile == folder) file.delete() }
    }

    /** Deletes every zip that waits; returns how many went. */
    suspend fun clear(): Int = withContext(io) { zips().count { it.delete() } }

    /** Deletes every zip of an hour or more; returns how many went. */
    suspend fun sweep(): Int = withContext(io) { zips().filter { clock() - it.lastModified() >= HOUR_MILLIS }.count { it.delete() } }

    private fun zips(): List<File> = folder.listFiles().orEmpty().filter { it.isFile }

    override fun toString(): String = "ShareCache"

    companion object {
        const val FOLDER = "customization-shares"
        const val HOUR_MILLIS = 60 * 60 * 1000L

        /** The `FileProvider`'s authority after the package's name. */
        const val AUTHORITY_SUFFIX = ".customizations"
    }
}
