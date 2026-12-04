package dev.kestrel.build.audit

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What the audit reads from an ELF shared library: the dynamic symbols that it imports, and the names of its sections. */
data class ElfLibrary(val imports: Set<String>, val sectionNames: List<String>)

/** Reads a little-endian ELF shared library. */
object ElfReader {
    private const val SHT_DYNSYM = 11

    private data class Section(val name: Int, val type: Int, val offset: Long, val size: Long, val link: Int, val entrySize: Long)

    /** Throws [IllegalArgumentException] for input that is not a readable little-endian ELF library. */
    fun read(bytes: ByteArray): ElfLibrary {
        require(
            bytes.size >= 64 && bytes[0] == 0x7F.toByte() && bytes[1] == 'E'.code.toByte() &&
                bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte(),
        ) { "Not an ELF file" }
        val is64 = when (bytes[4].toInt()) {
            1 -> false
            2 -> true
            else -> throw IllegalArgumentException("Unknown ELF class ${bytes[4]}")
        }
        require(bytes[5].toInt() == 1) { "Only little-endian ELF files are supported" }
        return try {
            readLibrary(bytes, is64)
        } catch (e: IndexOutOfBoundsException) {
            throw IllegalArgumentException("Truncated or malformed ELF file", e)
        }
    }

    private fun readLibrary(bytes: ByteArray, is64: Boolean): ElfLibrary {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val sectionTable = if (is64) buffer.getLong(0x28) else buffer.getInt(0x20).toUInt().toLong()
        val sectionHeaderSize = buffer.getShort(if (is64) 0x3A else 0x2E).toInt() and 0xFFFF
        val sectionCount = buffer.getShort(if (is64) 0x3C else 0x30).toInt() and 0xFFFF
        val sectionNameTable = buffer.getShort(if (is64) 0x3E else 0x32).toInt() and 0xFFFF
        val sections = (0 until sectionCount).map { index ->
            val base = (sectionTable + index.toLong() * sectionHeaderSize).toInt()
            if (is64) {
                Section(
                    name = buffer.getInt(base),
                    type = buffer.getInt(base + 0x04),
                    offset = buffer.getLong(base + 0x18),
                    size = buffer.getLong(base + 0x20),
                    link = buffer.getInt(base + 0x28),
                    entrySize = buffer.getLong(base + 0x38),
                )
            } else {
                Section(
                    name = buffer.getInt(base),
                    type = buffer.getInt(base + 0x04),
                    offset = buffer.getInt(base + 0x10).toUInt().toLong(),
                    size = buffer.getInt(base + 0x14).toUInt().toLong(),
                    link = buffer.getInt(base + 0x18),
                    entrySize = buffer.getInt(base + 0x24).toUInt().toLong(),
                )
            }
        }
        // Without a dynamic symbol table, the imports cannot be checked, so the library must not pass silently.
        val symbols = sections.firstOrNull { it.type == SHT_DYNSYM }
            ?: throw IllegalArgumentException("No dynamic symbol table")
        // The same for the section names, which tell whether the library carries debug information.
        val names = sections.getOrNull(sectionNameTable)
            ?: throw IllegalArgumentException("No table of section names")
        val strings = sections[symbols.link]
        val entrySize = if (symbols.entrySize > 0) {
            symbols.entrySize
        } else if (is64) {
            24L
        } else {
            16L
        }
        val imported = linkedSetOf<String>()
        for (index in 0 until (symbols.size / entrySize).toInt()) {
            val base = (symbols.offset + index * entrySize).toInt()
            val nameOffset = buffer.getInt(base)
            val sectionIndex = buffer.getShort(base + if (is64) 6 else 14).toInt() and 0xFFFF
            if (nameOffset != 0 && sectionIndex == 0) {
                imported += readString(bytes, (strings.offset + nameOffset).toInt())
            }
        }
        return ElfLibrary(imported, sections.map { readString(bytes, (names.offset + it.name).toInt()) })
    }

    private fun readString(bytes: ByteArray, start: Int): String {
        var end = start
        while (end < bytes.size && bytes[end] != 0.toByte()) end++
        return String(bytes, start, end - start, Charsets.US_ASCII)
    }
}

/** The rules of the native libraries in an APK (design spec, sections 13.2 and 17). */
object NativeLibraryRules {
    /**
     * Native functions that open network connections, resolve host names or addresses, or send DNS queries:
     * the public lookup and resolver functions of the NDK's libc and libandroid.
     */
    val NETWORK_SYMBOLS = setOf(
        "socket", "connect",
        "getaddrinfo", "getnameinfo", "gethostbyname", "gethostbyname_r", "gethostbyname2", "gethostbyname2_r",
        "gethostbyaddr", "gethostbyaddr_r", "res_query", "res_search",
        "__res_send", "__res_nsend", "__res_nquery", "__res_nsearch", "__res_querydomain", "__res_nquerydomain",
        "android_getaddrinfofornetwork", "android_res_nquery", "android_res_nsend",
    )

    /**
     * The reasons why a library of a release build breaks the rule that it carries nothing of the build machine, or none:
     * a section of debug information (`.debug_*`), whose DWARF names the folders of the sources, of the build and of the
     * NDK's headers, or one of [buildPaths], the build machine's folders, as a whole path in its [bytes]. A path counts with
     * either separator and in any letter case, as DWARF and Windows write it, and only where it begins a string of the
     * library and ends at a separator or the string's end, so that a short folder such as `/build` does not match the
     * same name inside the path of the machine that built a third-party library.
     */
    fun releaseLeaks(library: ElfLibrary, bytes: ByteArray, buildPaths: Collection<String>): List<String> {
        val debugSections = library.sectionNames.filter { it.startsWith(DEBUG_SECTION) }
        val text = String(bytes, Charsets.ISO_8859_1).lowercase()
        val paths = buildPaths.filter { path ->
            val lower = path.lowercase().trimEnd('/', '\\')
            lower.isNotEmpty() && (text.namesPath(lower.replace('\\', '/')) || text.namesPath(lower.replace('/', '\\')))
        }
        return debugSections.map { "carries the debug section $it" } + paths.map { "names the build machine's path $it" }
    }

    private fun String.namesPath(path: String): Boolean {
        var start = indexOf(path)
        while (start >= 0) {
            val end = start + path.length
            if ((start == 0 || endsString(this[start - 1])) && (end == length || this[end] in SEPARATORS || endsString(this[end]))) {
                return true
            }
            start = indexOf(path, start + 1)
        }
        return false
    }

    // A byte that cannot be part of a path: the NUL that ends a C string, whitespace or a quote.
    private fun endsString(c: Char) = c == '\u0000' || c.isWhitespace() || c in QUOTES

    private const val DEBUG_SECTION = ".debug_"
    private const val SEPARATORS = "/\\"
    private const val QUOTES = "\"'`"
}
