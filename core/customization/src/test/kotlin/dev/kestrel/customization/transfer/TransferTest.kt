package dev.kestrel.customization.transfer

import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.store.ApprovedFile
import org.apache.commons.compress.archivers.zip.UnixStat
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** The import's checks and the export's zip (main spec 22.3.6 and 22.3.8; plan 8C). */
class TransferTest {
    // ZipArchiveEntry(name) turns a FAT entry's backslashes into slashes; the test's zips hold each name as given, from
    // a FAT system, as a zip made on Windows does.
    private class AsGiven(name: String) : ZipArchiveEntry(name) {
        init {
            setPlatform(PLATFORM_UNIX)
            setName(name)
            setPlatform(PLATFORM_FAT)
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>, links: Set<String> = emptySet()): SeekableInMemoryByteChannel {
        val bytes = ByteArrayOutputStream()
        ZipArchiveOutputStream(bytes).use { out ->
            for ((name, data) in entries) {
                val entry = AsGiven(name)
                if (name in links) entry.unixMode = UnixStat.LINK_FLAG or 0x1FF
                out.putArchiveEntry(entry)
                out.write(data)
                out.closeArchiveEntry()
            }
        }
        return SeekableInMemoryByteChannel(bytes.toByteArray())
    }

    private fun text(value: String) = value.encodeToByteArray()

    // A zip from VS Code or another phone may hold the layout inside one folder; Kestrel reads the layout below it.
    @Test
    fun aZipStagesItsInstructionsFilesAndNamesEveryOtherFile() {
        val read = ZipImport.read(
            zip(
                "Kestrel/instructions/kestrel-instructions.md" to text("K\n"),
                "Kestrel/instructions/apps/org.telegram.messenger.instructions.md" to text("T\n"),
                "Kestrel/memory/owner.md" to text("- a = b\n"),
                "Kestrel/README.md" to text("readme\n"),
                "Kestrel/instructions/notes.md" to text("n\n"),
            ),
        )

        assertNull(read.problem)
        assertEquals(listOf("instructions/kestrel-instructions.md", "instructions/apps/org.telegram.messenger.instructions.md"), read.files.map { it.path })
        assertArrayEquals(text("T\n"), read.files[1].bytes)
        assertEquals(
            listOf(
                LeftOut("Kestrel/memory/owner.md", LeftOutReason.OTHER_DOMAIN),
                LeftOut("Kestrel/README.md", LeftOutReason.OTHER_DOMAIN),
                LeftOut("Kestrel/instructions/notes.md", LeftOutReason.NOT_INSTRUCTIONS),
            ),
            read.leftOut,
        )
    }

    // Spec 22.3.8: a path that is absolute, holds .. or a backslash, or leaves the layout is refused ("zip slip"), and a
    // symbolic link is refused.
    @Test
    fun aZipSlipAndASymbolicLinkAreRefused() {
        val read = ZipImport.read(
            zip(
                "../instructions/a.instructions.md" to text("a\n"),
                "/instructions/b.instructions.md" to text("b\n"),
                "instructions\\c.instructions.md" to text("c\n"),
                "instructions/d.instructions.md" to text("/etc/passwd"),
                "instructions/.e.instructions.md" to text("e\n"),
                "instructions/f.instructions.md" to text("f\n"),
                links = setOf("instructions/d.instructions.md"),
            ),
        )

        assertEquals(listOf("instructions/f.instructions.md"), read.files.map { it.path })
        assertEquals(
            listOf(LeftOutReason.UNSAFE, LeftOutReason.UNSAFE, LeftOutReason.UNSAFE, LeftOutReason.LINK, LeftOutReason.HIDDEN),
            read.leftOut.map { it.reason },
        )
    }

    // Spec 22.3.6: every read is streamed with its limit and stops at the limit plus one byte, whatever the zip declares.
    @Test
    fun anEntryThatInflatesPastItsLimitIsRefused() {
        val read = ZipImport.read(
            zip(
                "instructions/huge.instructions.md" to ByteArray(32 * 1024 * 1024),
                "instructions/edge.instructions.md" to ByteArray(Limits.FILE) { 'a'.code.toByte() },
                "instructions/over.instructions.md" to ByteArray(Limits.FILE + 1) { 'a'.code.toByte() },
            ),
        )

        assertEquals(listOf("instructions/edge.instructions.md"), read.files.map { it.path })
        assertEquals(listOf(LeftOutReason.TOO_LARGE, LeftOutReason.TOO_LARGE), read.leftOut.map { it.reason })
    }

    @Test
    fun anImportStopsAt200Files() {
        val read = ZipImport.read(zip(*Array(205) { "instructions/f$it.instructions.md" to text("$it\n") }))

        assertEquals(Limits.IMPORT_FILES, read.files.size)
        assertEquals(List(5) { LeftOutReason.TOO_MANY }, read.leftOut.map { it.reason })
    }

    @Test
    fun anImportStopsAt4MbUnpacked() {
        val size = 63 * 1024
        val read = ZipImport.read(zip(*Array(70) { "instructions/f$it.instructions.md" to ByteArray(size) { 'a'.code.toByte() } }))

        assertEquals(Limits.IMPORT_BYTES / size, read.files.size)
        assertEquals(List(70 - Limits.IMPORT_BYTES / size) { LeftOutReason.OVER_TOTAL }, read.leftOut.map { it.reason })
    }

    // Spec 22.3.6: paths at most 4 folders deep below the zip's root.
    @Test
    fun aPathMoreThanFourFoldersBelowTheZipsRootIsRefused() {
        val read = ZipImport.read(zip("a/b/c/d/instructions/x.instructions.md" to text("x\n"), "a/instructions/y.instructions.md" to text("y\n")))

        assertEquals(listOf("instructions/y.instructions.md"), read.files.map { it.path })
        assertEquals(listOf(LeftOut("a/b/c/d/instructions/x.instructions.md", LeftOutReason.TOO_DEEP)), read.leftOut)
    }

    // Spec 22.3.8: a folder that the owner picks is read by the same checks, entry by entry.
    @Test
    fun aPickedFolderIsCheckedAsAZipIs() {
        val opened = mutableListOf<String>()
        fun entry(path: String, bytes: ByteArray) = ImportEntry(path, link = false) { opened += path; ByteArrayInputStream(bytes) }

        val read = ImportChecks.read(
            listOf(
                entry("instructions/a.instructions.md", text("a\n")),
                entry("memory/owner.md", text("m\n")),
                entry("instructions/b.instructions.md", ByteArray(Limits.FILE + 1)),
            ),
        )

        assertEquals(listOf("instructions/a.instructions.md"), read.files.map { it.path })
        assertEquals(listOf(LeftOutReason.OTHER_DOMAIN, LeftOutReason.TOO_LARGE), read.leftOut.map { it.reason })
        // A file outside the layout is never even opened.
        assertEquals(listOf("instructions/a.instructions.md", "instructions/b.instructions.md"), opened)
    }

    // Spec 22.3.6: every byte that the import reads counts against its 4 MB, and once they are read no entry is opened.
    @Test
    fun theImportStopsReadingAtItsTotalLimit() {
        val opened = mutableListOf<String>()
        val block = ByteArray(Limits.FILE) { 'a'.code.toByte() }
        val entries = (1..70).map { n -> ImportEntry("instructions/f$n.instructions.md", link = false) { opened += "f$n"; ByteArrayInputStream(block) } }

        val read = ImportChecks.read(entries)

        assertEquals(Limits.IMPORT_BYTES / Limits.FILE, read.files.size)
        assertEquals(read.files.size, opened.size)
        assertEquals(List(70 - read.files.size) { LeftOutReason.OVER_TOTAL }, read.leftOut.map { it.reason })
    }

    @Test
    fun bytesThatAreNoZipOrAZipThatIsTooLargeAreNamed() {
        assertEquals(ImportProblem.NOT_A_ZIP, ZipImport.read(SeekableInMemoryByteChannel(text("not a zip"))).problem)
        assertEquals(ImportProblem.TOO_LARGE, ZipImport.read(SeekableInMemoryByteChannel(ByteArray(ZipImport.ZIP_LIMIT + 1))).problem)
    }

    // Spec 22.3.3 and 22.3.8: an export holds the approved revisions that pass the gate, in the folder's layout, and names
    // each that it left out and why.
    @Test
    fun anExportHoldsOnlyWhatPassesTheGateAndNamesTheRest() {
        val passing = ApprovedFile("i1", "instructions/a.instructions.md", text("A\n"), passes = true, gate = GateResult.Passes)
        val secret = ApprovedFile("i2", "instructions/b.instructions.md", text("4111 1111 1111 1111\n"), passes = false, gate = GateResult.Secret("CARD"))
        val plan = ZipExport.plan(listOf(passing, secret))
        val out = ByteArrayOutputStream()

        ZipExport.write(plan, out)

        assertEquals(listOf(secret), plan.leftOut)
        val written = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            generateSequence { zip.nextEntry }.forEach { written[it.name] = zip.readBytes() }
        }
        assertEquals(setOf("instructions/a.instructions.md"), written.keys)
        assertArrayEquals(text("A\n"), written.getValue("instructions/a.instructions.md"))
    }

    // A share of one file that the gate keeps private has nothing to share.
    @Test
    fun aShareOfAPrivateFileHasNothingToShare() {
        val private = ApprovedFile("i1", "instructions/a.instructions.md", text("[OTP_1]\n"), passes = false, gate = GateResult.Placeholder)

        val plan = ZipExport.plan(listOf(private))

        assertEquals(emptyList<ApprovedFile>(), plan.included)
        assertEquals(listOf(private), plan.leftOut)
    }
}
