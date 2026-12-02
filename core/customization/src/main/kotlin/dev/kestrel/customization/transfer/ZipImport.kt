package dev.kestrel.customization.transfer

import dev.kestrel.customization.format.Limits
import org.apache.commons.compress.archivers.zip.UnicodePathExtraField
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.util.zip.ZipEntry

/**
 * A zip that the owner picked (spec 22.3.8): Kestrel opens it only when it is at most [ZIP_LIMIT] bytes, so that its
 * central directory is bounded too, reads that directory, which alone says whether an entry is a symbolic link, and
 * gives its files to [ImportChecks] in their order in the zip, each streamed from its own entry. The path that the
 * checks see is the name as the zip stored it, never one that the library rewrote (a FAT entry's backslashes) or took
 * from an extra field; a name that the zip's readers read differently (no UTF-8, another name in its Unicode Path field,
 * or another name in its local header, which a streaming reader reads), and an entry packed otherwise than stored or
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
            ImportChecks.read(entries.map { (entry, name) -> ImportEntry(name.text, flaw(channel, entry, name)) { opened.getInputStream(entry) } })
        }
    }

    // The local header's fixed part: its signature, then 22 bytes, then the name's and the extra field's lengths.
    private const val LOCAL_SIGNATURE = 0x04034b50
    private const val LOCAL_FIXED = 30
    private const val LOCAL_NAME_LENGTH = 26

    private fun flaw(channel: SeekableByteChannel, entry: ZipArchiveEntry, name: StoredName): EntryFlaw? = when {
        entry.isUnixSymlink -> EntryFlaw.LINK
        !name.utf8 || unicodePath(entry)?.let { it != name.text } == true -> EntryFlaw.AMBIGUOUS_NAME
        localName(channel, entry)?.contentEquals(entry.rawName) != true -> EntryFlaw.AMBIGUOUS_NAME
        entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED -> EntryFlaw.UNSUPPORTED_METHOD
        else -> null
    }

    // The name that a reader of Unicode Path fields shows instead of the stored one.
    private fun unicodePath(entry: ZipArchiveEntry): String? =
        (entry.getExtraField(UnicodePathExtraField.UPATH_ID) as? UnicodePathExtraField)?.unicodeName?.let { String(it, Charsets.UTF_8) }

    // The name in [entry]'s local header, as its bytes, or null when no local header stands at the offset that the
    // central directory gives.
    private fun localName(channel: SeekableByteChannel, entry: ZipArchiveEntry): ByteArray? {
        val fixed = read(channel, entry.localHeaderOffset, LOCAL_FIXED) ?: return null
        if (fixed.getInt(0) != LOCAL_SIGNATURE) return null
        val length = fixed.getShort(LOCAL_NAME_LENGTH).toInt() and 0xFFFF
        return read(channel, entry.localHeaderOffset + LOCAL_FIXED, length)?.array()
    }

    // [size] bytes of [channel] from [position], little-endian as a zip's numbers are; null when the channel ends first.
    private fun read(channel: SeekableByteChannel, position: Long, size: Int): ByteBuffer? {
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        channel.position(position)
        while (buffer.hasRemaining()) if (channel.read(buffer) < 0) return null
        return buffer
    }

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
