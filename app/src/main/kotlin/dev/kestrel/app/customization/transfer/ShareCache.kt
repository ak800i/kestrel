package dev.kestrel.app.customization.transfer

import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ZipExport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.random.Random

/**
 * The share's zips in Kestrel's cache (spec 22.3.8; plan 8C), in [folder], which only a `FileProvider` that is not
 * exported serves, with a read grant for the receiver that the owner picks. Only this class writes the folder, and the
 * screen's model lets one share wait at a time (CustomizationsModel's share), so the folder itself is the state of what
 * waits: no screen has to remember a zip, and a screen that Android recreated meanwhile deletes it as well. A zip goes
 * when the share sheet returns ([clear]), when "Delete all customizations" runs ([clear]), an hour after [write] by
 * [clock] in [scope], which lives as long as Kestrel's process, and else, after a process that ended before that hour,
 * at the next [sweep] (each start of Kestrel and of the Customizations screen). Each zip's time is [clock]'s, so that the
 * sweep reads no clock of the file system. The files are read and written on [io].
 */
internal class ShareCache(
    private val folder: File,
    private val clock: () -> Long,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Writes [plan]'s zip, named after [name], and deletes it an hour after the write unless the share's return deleted it
     * first. A write that fails in any way, or that is cancelled, leaves no zip.
     */
    suspend fun write(plan: ExportPlan, name: String): File {
        val written = clock()
        val file = File(folder, "$name-%08x.zip".format(Random.nextInt()))
        try {
            withContext(io) {
                folder.mkdirs()
                file.outputStream().use { ZipExport.write(plan, it) }
                file.setLastModified(written)
            }
        } catch (e: Throwable) {
            withContext(NonCancellable) { delete(file) }
            throw e
        }
        scope.launch {
            untilAnHourAfter(written)
            delete(file)
        }
        return file
    }

    suspend fun delete(file: File) {
        withContext(io) { if (file.parentFile == folder) file.delete() }
    }

    /** Whether [file] is one of the zips that wait. */
    suspend fun holds(file: File): Boolean = withContext(io) { file.parentFile == folder && file.isFile }

    // The hour is [clock]'s, read at least once a minute: a delay's own time stops while the phone sleeps, so a phone that
    // slept past the hour deletes the zip within a minute after it wakes.
    private suspend fun untilAnHourAfter(written: Long) {
        while (true) {
            val left = HOUR_MILLIS - (clock() - written)
            if (left <= 0) return
            delay(minOf(left, STEP_MILLIS))
        }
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
        const val STEP_MILLIS = 60 * 1000L

        /** The `FileProvider`'s authority after the package's name. */
        const val AUTHORITY_SUFFIX = ".customizations"
    }
}
