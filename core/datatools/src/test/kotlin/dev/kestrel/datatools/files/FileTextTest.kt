package dev.kestrel.datatools.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

/** What a file's content is, and in which encoding (D56). */
class FileTextTest {
    private val sentence = "Račun za struju: 1.200 RSD\nПлаћено"

    private fun plain(bytes: ByteArray): FileText.Plain = FileText.of(bytes) as FileText.Plain

    @Test
    fun aTextIsReadInItsOwnEncodingAndAGuessIsNamed() {
        val marks = mapOf(Charsets.UTF_16LE to byteArrayOf(-1, -2), Charsets.UTF_16BE to byteArrayOf(-2, -1))
        for ((charset, mark) in marks) assertEquals(sentence to false, plain(mark + sentence.toByteArray(charset)).let { it.text to it.guessed })
        for (mark in listOf(byteArrayOf(), byteArrayOf(-17, -69, -65))) assertEquals(sentence to false, plain(mark + sentence.toByteArray()).let { it.text to it.guessed })

        val older = plain("Račun: šećer, đak".toByteArray(Charset.forName("windows-1250")))
        assertEquals("Račun: šećer, đak" to true, older.text to older.guessed)
    }

    @Test
    fun aFileWithAZeroByteOrAPdfsStartIsNoText() {
        assertEquals(FileText.Binary, FileText.of(byteArrayOf(80, 75, 3, 4, 0, 0)))
        assertEquals(FileText.Binary, FileText.of("%PDF-1.7\n1 0 obj".toByteArray()))
        assertEquals(FileText.Empty, FileText.of(ByteArray(0)))
    }

    @Test
    fun aLongFileIsCutAlsoInsideACharacter() {
        val whole = plain(ByteArray(FileText.LIMIT) { 'a'.code.toByte() })
        assertFalse(whole.cut)

        // The limit falls between the two bytes of a letter.
        val long = plain(("a" + "š".repeat(FileText.LIMIT)).toByteArray().copyOf(FileText.LIMIT + 1))
        assertTrue(long.cut)
        assertFalse(long.guessed)
        assertEquals("a" + "š".repeat((FileText.LIMIT - 1) / 2), long.text)
    }

    @Test
    fun aPrivateKeyIsNoTextForTheModel() {
        for (head in listOf("-----BEGIN PRIVATE KEY-----", "-----BEGIN OPENSSH PRIVATE KEY-----", "-----BEGIN RSA PRIVATE KEY-----", "PuTTY-User-Key-File-3: ssh-ed25519")) {
            assertEquals(head, FileText.PrivateKey, FileText.of("notes\n$head\nabc".toByteArray()))
        }
        assertEquals("-----BEGIN PUBLIC KEY-----", plain("-----BEGIN PUBLIC KEY-----".toByteArray()).text)
    }
}
