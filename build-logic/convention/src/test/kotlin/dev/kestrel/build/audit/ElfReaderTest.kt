package dev.kestrel.build.audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ElfReaderTest {
    private fun library(name: String): ByteArray =
        javaClass.getResourceAsStream("/elf/$name")!!.use { it.readBytes() }

    private fun rejectionOf(bytes: ByteArray): String? =
        assertThrows(IllegalArgumentException::class.java) { ElfReader.read(bytes) }.message

    @Test
    fun readsImportsFrom64BitLibrary() {
        val imports = ElfReader.read(library("libnet-arm64.so")).imports
        assertTrue(imports.containsAll(listOf("socket", "connect", "getaddrinfo")))
    }

    @Test
    fun readsImportsFrom32BitLibrary() {
        val imports = ElfReader.read(library("libnet-arm32.so")).imports
        assertTrue(imports.containsAll(listOf("socket", "connect", "getaddrinfo")))
    }

    @Test
    fun doesNotReportExportedFunctions() {
        assertFalse(ElfReader.read(library("libnet-arm64.so")).imports.contains("kestrel_open"))
        assertFalse(ElfReader.read(library("libnet-arm32.so")).imports.contains("kestrel_open"))
    }

    @Test
    fun libraryWithoutNetworkingHasNoNetworkImports() {
        val imports = ElfReader.read(library("libquiet-arm64.so")).imports
        assertTrue(imports.contains("strlen"))
        assertEquals(emptySet<String>(), imports.intersect(NativeLibraryRules.NETWORK_SYMBOLS))
    }

    @Test
    fun rejectsFilesThatAreNotElf() {
        assertEquals("Not an ELF file", rejectionOf(ByteArray(64)))
    }

    @Test
    fun rejectsUnknownClassesAndBigEndianFiles() {
        assertEquals("Unknown ELF class 3", rejectionOf(library("libquiet-arm64.so").also { it[4] = 3 }))
        assertEquals("Only little-endian ELF files are supported", rejectionOf(library("libquiet-arm64.so").also { it[5] = 2 }))
    }

    @Test
    fun rejectsLibrariesWithoutDynamicSymbolTable() {
        // Setting the section count to zero hides every section, as some packers do.
        val withoutSections = library("libquiet-arm64.so").also {
            it[0x3C] = 0
            it[0x3D] = 0
        }
        assertEquals("No dynamic symbol table", rejectionOf(withoutSections))
    }

    @Test
    fun rejectsTruncatedFiles() {
        assertEquals("Truncated or malformed ELF file", rejectionOf(library("libnet-arm64.so").copyOf(1024)))
    }

    @Test
    fun readsTheSectionNames() {
        val names = ElfReader.read(library("libquiet-debug-arm64.so")).sectionNames
        assertTrue(names.containsAll(listOf(".dynsym", ".text", ".debug_info")))
        assertFalse(ElfReader.read(library("libquiet-arm64.so")).sectionNames.any { it.startsWith(".debug_") })
    }

    @Test
    fun aReleaseLibraryMayCarryNoDebugInformationAndNoPathOfTheBuildMachine() {
        val bytes = library("libquiet-debug-arm64.so")
        // The fixture's DWARF names C:/kestrel-fixture; a Windows path with backslashes and in another case matches it.
        val paths = listOf("c:\\Kestrel-Fixture\\", "D:\\AndroidVMs\\SDK")
        val leaks = NativeLibraryRules.releaseLeaks(ElfReader.read(bytes), bytes, paths)

        assertTrue(leaks.contains("carries the debug section .debug_info"))
        assertTrue(leaks.contains("names the build machine's path c:\\Kestrel-Fixture\\"))
        assertFalse(leaks.any { it.contains("AndroidVMs") })
    }

    @Test
    fun aStrippedLibraryWithoutTheBuildMachinesPathsPasses() {
        val bytes = library("libquiet-arm64.so")

        val leaks = NativeLibraryRules.releaseLeaks(ElfReader.read(bytes), bytes, listOf("C:\\kestrel-fixture"))
        assertEquals(emptyList<String>(), leaks)
    }

    @Test
    fun aBuildMachinesPathCountsOnlyAsAWholePathThatBeginsAString() {
        val library = ElfLibrary(emptySet(), listOf(".dynsym", ".text"))
        // A third-party library names the folders of the machine that built it, in which a short root such as /build recurs.
        val thirdParty = "\u0000/home/x/project/build/y.cc\u0000/usr/src/z.h\u0000-I/build\u0000".toByteArray(Charsets.ISO_8859_1)
        assertEquals(emptyList<String>(), NativeLibraryRules.releaseLeaks(library, thirdParty, listOf("/build", "/src")))

        val ours = "\u0000/build/app/x.cc\u0000\"/src\"\u0000/BUILD".toByteArray(Charsets.ISO_8859_1)
        assertEquals(
            listOf("names the build machine's path /build", "names the build machine's path /src", "names the build machine's path /Build"),
            NativeLibraryRules.releaseLeaks(library, ours, listOf("/build", "/src", "/Build")),
        )
        // Nor does a folder of the fixture's DWARF that recurs inside its whole path, C:/kestrel-fixture/src/quiet.c.
        val debug = library("libquiet-debug-arm64.so")
        assertFalse(NativeLibraryRules.releaseLeaks(ElfReader.read(debug), debug, listOf("/src", "/kestrel-fixture")).any { it.startsWith("names") })
    }
}
