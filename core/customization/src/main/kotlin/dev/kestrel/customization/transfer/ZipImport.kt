package dev.kestrel.customization.transfer

import dev.kestrel.customization.format.Limits
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.IOException
import java.nio.channels.SeekableByteChannel

/**
 * A zip that the owner picked (spec 22.3.8): Kestrel opens it only when it is at most [ZIP_LIMIT] bytes, so that its
 * central directory is bounded too, reads that directory, which alone says whether an entry is a symbolic link, and
 * gives its files to [ImportChecks] in their order in the zip, each streamed from its own entry. Bytes that are no zip
 * are [ImportProblem.NOT_A_ZIP]. It never writes anywhere.
 */
object ZipImport {
    /** The import's limit unpacked, with room for the zip's own headers. */
    const val ZIP_LIMIT = Limits.IMPORT_BYTES + 1024 * 1024

    fun read(channel: SeekableByteChannel): ImportRead {
        if (channel.size() > ZIP_LIMIT) return ImportRead(emptyList(), emptyList(), ImportProblem.TOO_LARGE)
        val zip = try {
            ZipFile.builder().setSeekableByteChannel(channel).get()
        } catch (e: IOException) {
            return ImportRead(emptyList(), emptyList(), ImportProblem.NOT_A_ZIP)
        }
        return zip.use { opened ->
            val entries = opened.entriesInPhysicalOrder.toList().filterNot { it.isDirectory }
            ImportChecks.read(entries.map { entry -> ImportEntry(storedName(entry), entry.isUnixSymlink) { opened.getInputStream(entry) } })
        }
    }

    private const val BACKSLASH = '\\'.code.toByte()

    // Commons Compress turns the backslashes of a name that a FAT system stored without a slash into slashes; the
    // import checks the name as the zip stored it, so that a backslash is refused (spec 22.3.8).
    private fun storedName(entry: ZipArchiveEntry): String {
        val raw = entry.rawName ?: return entry.name
        return if (BACKSLASH in raw && '\\' !in entry.name) entry.name.replace('/', '\\') else entry.name
    }
}
