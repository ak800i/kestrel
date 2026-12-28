package dev.kestrel.datatools.files

import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** What `read_file` finds in a file (D56): whether it is a text is decided by its content, never by its name. */
internal sealed interface FileText {
    /** [cut] says that the file is longer, and [guessed] that nothing in it tells its encoding. */
    class Plain(val text: String, val cut: Boolean, val guessed: Boolean) : FileText

    data object Empty : FileText

    data object Binary : FileText

    /** It holds a private key, whose whole form the redactor does not know. */
    data object PrivateKey : FileText

    companion object {
        /** How much of a file is read: more than the characters that the agent keeps of a text, in any of the encodings. */
        const val LIMIT = 128 * 1024
        private const val PROBE = 8 * 1024
        private val UTF_8_MARK = bytes(0xEF, 0xBB, 0xBF)
        private val UTF_16_MARKS = listOf(bytes(0xFF, 0xFE) to Charsets.UTF_16LE, bytes(0xFE, 0xFF) to Charsets.UTF_16BE)

        // A PDF begins like a text and need not have a zero byte near its start.
        private val PDF = "%PDF-".toByteArray()

        // The usual encoding of older Serbian files.
        private val OLDER = Charset.forName("windows-1250")
        private val KEY = Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY|PuTTY-User-Key-File-")

        fun of(file: File): FileText = of(file.inputStream().use { it.readNBytes(LIMIT + 1) })

        /** The start of a file, one byte longer than [LIMIT] when the file goes on. */
        fun of(start: ByteArray): FileText {
            if (start.isEmpty()) return Empty
            val cut = start.size > LIMIT
            val bytes = if (cut) start.copyOf(LIMIT) else start
            val marked = UTF_16_MARKS.firstOrNull { (mark) -> bytes.begins(mark) }
            if (marked == null && (bytes.begins(PDF) || bytes.take(PROBE).any { it == 0.toByte() })) return Binary
            val utf8 = if (marked == null) utf8(if (bytes.begins(UTF_8_MARK)) bytes.copyOfRange(UTF_8_MARK.size, bytes.size) else bytes, cut) else null
            val text = marked?.let { (mark, charset) -> String(bytes, mark.size, bytes.size - mark.size, charset) } ?: utf8 ?: String(bytes, OLDER)
            return if (KEY.containsMatchIn(text)) PrivateKey else Plain(text, cut, guessed = marked == null && utf8 == null)
        }

        // The text, or null when the bytes are no UTF-8; the end of a cut file may lie inside a character.
        private fun utf8(bytes: ByteArray, cut: Boolean): String? {
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            val text = CharBuffer.allocate(bytes.size)
            return if (decoder.decode(ByteBuffer.wrap(bytes), text, !cut).isError) null else text.flip().toString()
        }

        private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

        private fun ByteArray.begins(start: ByteArray) = size >= start.size && start.indices.all { this[it] == start[it] }
    }
}
