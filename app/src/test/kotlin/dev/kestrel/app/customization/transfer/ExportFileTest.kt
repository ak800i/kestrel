package dev.kestrel.app.customization.transfer

import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.store.ApprovedFile
import dev.kestrel.customization.transfer.ZipExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipInputStream

/** The export's file (spec 22.3.8; plan 8C): the zip of what the gate passes, and an empty file when the write fails. */
class ExportFileTest {
    // A document whose every open empties it, as the mode "wt" does.
    private class Document(private val failAfter: Int? = null) {
        var bytes = ByteArray(0)
        var opens = 0

        fun open(): OutputStream {
            opens++
            bytes = ByteArray(0)
            val limit = if (opens == 1) failAfter else null
            return object : ByteArrayOutputStream() {
                override fun write(b: Int) {
                    if (limit != null && size() + 1 > limit) throw IOException("full")
                    super.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (limit != null && size() + len > limit) throw IOException("full")
                    super.write(b, off, len)
                }

                override fun close() {
                    bytes = toByteArray()
                }
            }
        }
    }

    private val gate = WriteGate()
    private val plan = ZipExport.plan(
        listOf(
            ApprovedFile.checked(gate, "i1", "instructions/travel.instructions.md", "A\n".encodeToByteArray(), private = false),
            ApprovedFile.checked(gate, "i2", "instructions/other.instructions.md", "[OTP_1]\n".encodeToByteArray(), private = false),
        ),
    )

    @Test
    fun anExportHoldsTheZipOfWhatTheGatePasses() {
        val document = Document()

        assertTrue(ExportFile.write(document::open, plan))

        val names = ZipInputStream(document.bytes.inputStream()).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
        assertEquals(listOf("instructions/travel.instructions.md"), names)
    }

    // Spec 22.3.8: "When an export fails, Kestrel empties the file."
    @Test
    fun aFailedExportEmptiesTheFile() {
        val document = Document(failAfter = 10)

        assertFalse(ExportFile.write(document::open, plan))

        assertEquals(2, document.opens)
        assertEquals(0, document.bytes.size)
    }

    // A provider that refuses the document or its mode "wt" fails the export with a result, never with its exception.
    @Test
    fun aProviderThatRefusesTheDocumentFailsTheExport() {
        var opens = 0

        assertFalse(ExportFile.write({ opens++; throw UnsupportedOperationException("mode") }, plan))

        assertEquals(2, opens)
    }
}
