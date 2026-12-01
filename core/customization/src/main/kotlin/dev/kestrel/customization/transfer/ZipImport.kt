package dev.kestrel.customization.transfer

import dev.kestrel.customization.format.Limits
import org.apache.commons.compress.archivers.zip.UnicodePathExtraField
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.util.zip.ZipEntry

/**
 * A zip that the owner picked (spec 22.3.8): Kestrel opens it only when it is at most [ZIP_LIMIT] bytes, so that its
 * central directory is bounded too, reads that directory, which alone says whether an entry is a symbolic link, and
 * gives its files to [ImportChecks] in their order in the zip, each streamed from its own entry. The path that the
 * checks see is the name as the zip stored it, never one that the library rewrote (a FAT entry's backslashes) or took
 * from an extra field; a name that the zip's readers read differently, and an entry packed otherwise than stored or
 * deflated, are flagged and never opened. Bytes that are no zip are [ImportProblem.NOT_A_ZIP]. It never writes anywhere.
 */
object ZipImport {
    /** The import's limit unpacked, with room for the zip's own headers. */
    const val ZIP_LIMIT = Limits.IMPORT_BYTES + 1024 * 1024

    fun read(channel: SeekableByteChannel): ImportRead {
        if (channel.size() > ZIP_LIMIT) return ImportRead(emptyList(), emptyList(), ImportProblem.TOO_LARGE)
        val zip = try {
            ZipFile.builder().setSeekableByteChannel(channel).setUseUnicodeExtraFields(false).get()
        } catch (e: IOException) {
            return ImportRead(emptyList(), emptyList(), ImportProblem.NOT_A_ZIP)
        }
        return zip.use { opened ->
            val entries = opened.entriesInPhysicalOrder.toList()
                .map { entry -> entry to StoredName.of(entry.rawName) }
                .filterNot { (_, name) -> name.text.endsWith('/') }
            ImportChecks.read(entries.map { (entry, name) -> ImportEntry(name.text, flaw(entry, name)) { opened.getInputStream(entry) } })
        }
    }

    private fun flaw(entry: ZipArchiveEntry, name: StoredName): EntryFlaw? = when {
        entry.isUnixSymlink -> EntryFlaw.LINK
        !name.utf8 || unicodePath(entry)?.let { it != name.text } == true -> EntryFlaw.AMBIGUOUS_NAME
        entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED -> EntryFlaw.UNSUPPORTED_METHOD
        else -> null
    }

    // The name that a reader of Unicode Path fields shows instead of the stored one.
    private fun unicodePath(entry: ZipArchiveEntry): String? =
        (entry.getExtraField(UnicodePathExtraField.UPATH_ID) as? UnicodePathExtraField)?.unicodeName?.let { String(it, Charsets.UTF_8) }

    // An entry's name as the zip stored it, read as UTF-8; [utf8] is false when its bytes are no UTF-8, so that readers
    // of other encodings read another name.
    private class StoredName(val text: String, val utf8: Boolean) {
        companion object {
            fun of(raw: ByteArray): StoredName = try {
                StoredName(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString(), utf8 = true)
            } catch (e: CharacterCodingException) {
                StoredName(String(raw, Charsets.UTF_8), utf8 = false)
            }
        }
    }
}