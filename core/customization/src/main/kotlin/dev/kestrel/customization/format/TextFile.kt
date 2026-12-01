package dev.kestrel.customization.format

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Why bytes are no file that Kestrel reads (spec 22.3.5): each is its fixed word. */
enum class TextRefusal(val wire: String) {
    NOT_UTF8("not-utf-8"),
    NUL("nul"),
}

/** Bytes read as a file's text, or why they are none. toString prints only the length. */
sealed interface TextRead {
    data class Text(val text: String) : TextRead {
        override fun toString(): String = "Text(${text.length} chars)"
    }

    data class Refused(val reason: TextRefusal) : TextRead
}

/**
 * A file's bytes as text (spec 22.3.5): strict UTF-8, so that a malformed sequence is refused rather than replaced, and
 * without NUL. A leading byte-order mark is dropped, because an editor may write one and it is no character of the text.
 */
object TextFile {
    private const val BYTE_ORDER_MARK = '\uFEFF'

    fun read(bytes: ByteArray): TextRead {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            return TextRead.Refused(TextRefusal.NOT_UTF8)
        }
        if ('\u0000' in text) return TextRead.Refused(TextRefusal.NUL)
        return TextRead.Text(text.removePrefix(BYTE_ORDER_MARK.toString()))
    }
}
