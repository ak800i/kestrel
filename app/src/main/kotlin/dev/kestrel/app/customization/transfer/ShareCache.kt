package dev.kestrel.app.customization.transfer

import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ZipExport
import java.io.File
import java.io.IOException
import kotlin.random.Random

/**
 * The share's zips in Kestrel's cache (spec 22.3.8; plan 8C), in [folder], which only a `FileProvider` that is not
 * exported serves, with a read grant for the receiver that the owner picks. A zip goes when the share sheet returns
 * ([delete]), and else after an hour ([sweep], at each start of Kestrel and of the Customizations screen). Each zip's time
 * is [clock]'s, so that the sweep reads no clock of the file system.
 */
internal class ShareCache(private val folder: File, private val clock: () -> Long) {
    fun write(plan: ExportPlan, name: String): File {
        folder.mkdirs()
        val file = File(folder, "$name-%08x.zip".format(Random.nextInt()))
        try {
            file.outputStream().use { ZipExport.write(plan, it) }
            file.setLastModified(clock())
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        return file
    }

    fun delete(file: File) {
        if (file.parentFile == folder) file.delete()
    }

    /** Deletes every zip of an hour or more; returns how many went. */
    fun sweep(): Int = folder.listFiles().orEmpty().filter { clock() - it.lastModified() >= HOUR_MILLIS }.count { it.delete() }

    override fun toString(): String = "ShareCache"

    companion object {
        const val FOLDER = "customization-shares"
        const val HOUR_MILLIS = 60 * 60 * 1000L

        /** The `FileProvider`'s authority after the package's name. */
        const val AUTHORITY_SUFFIX = ".customizations"
    }
}
