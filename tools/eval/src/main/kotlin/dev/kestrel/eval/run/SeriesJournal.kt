package dev.kestrel.eval.run

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * The series' journal in its work folder (plan 8D, review round 3, C3): what the series changed on the device that a
 * series that died must put back, recorded before the change: the sessions' folders that it makes with the shell, and
 * the fixture app's All-files access mode as it was before the series changed it, and the
 * modes of Android's two accesses of Kestrel's file tools (D56). Every write is atomic, by the same rule
 * as the scripts' `Write-AtomicFile`: the whole new content into `<name>.next` in the same folder, forced to the disk,
 * then `Files.move(…, ATOMIC_MOVE, REPLACE_EXISTING)`, which on Windows is one `MoveFileEx` with
 * `MOVEFILE_REPLACE_EXISTING` within one NTFS volume, a single logged rename; so a series that dies leaves the old journal
 * or the new one whole, never half a journal. The next open reads it on every entry ([EvaluationSession.open]).
 *
 * A session's folder has two states (review round 6, 2): `prepared <session>`, written before Kestrel reserves the folder
 * and the series makes it, and `made <session>`, written only after the series' own exclusive mkdir made it. Only a made
 * folder is ever deleted ([SessionFolders]); a prepared one is the series' only once its mkdir's result is known.
 */
class SeriesJournal(work: Path) {
    private val folders = work.resolve("session-folders.txt")
    private val appops = work.resolve("testapp-appops.txt")
    private val fileAccess = work.resolve("file-access-appops.txt")

    /** The sessions whose folders the series made. */
    fun sessions(): List<String> = entries().filter { it.first == MADE }.map { it.second }

    /** The sessions whose folders the series prepared and whose mkdir's result it never recorded. */
    fun prepared(): List<String> = entries().filter { it.first == PREPARED }.map { it.second }

    fun prepare(session: String) = set(session, PREPARED)

    /** Records that the series' own mkdir made [session]'s folder. */
    fun confirm(session: String) = set(session, MADE)

    fun removeSession(session: String) = write(folders, entries().filter { it.second != session }.map { "${it.first} ${it.second}" })

    private fun set(session: String, state: String) {
        require(SESSION.matches(session)) { "A session is 32 hex digits" }
        write(folders, entries().filter { it.second != session }.map { "${it.first} ${it.second}" } + "$state $session")
    }

    private fun entries(): List<Pair<String, String>> = lines(folders).mapNotNull { line ->
        line.split(' ').takeIf { it.size == 2 && it[0] in setOf(PREPARED, MADE) && SESSION.matches(it[1]) }?.let { it[0] to it[1] }
    }

    /** The fixture app's All-files access mode before the series changed it, while the change is not put back. */
    fun appopsBaseline(): String? = lines(appops).firstOrNull()?.takeIf { MODE.matches(it) }

    fun recordAppops(baseline: String) {
        require(MODE.matches(baseline)) { "An appops mode is a word" }
        write(appops, listOf(baseline))
    }

    fun clearAppops() = write(appops, emptyList())

    /** The modes of All-files access and of opening the installer before the series changed them, while they are not put back. */
    fun fileAccessBaseline(): List<String>? = lines(fileAccess).takeIf { modes -> modes.size == 2 && modes.all(MODE::matches) }

    fun recordFileAccess(baseline: List<String>) {
        require(baseline.size == 2 && baseline.all(MODE::matches)) { "Two appops modes are two words" }
        write(fileAccess, baseline)
    }

    fun clearFileAccess() = write(fileAccess, emptyList())

    private fun lines(file: Path): List<String> = if (Files.exists(file)) Files.readAllLines(file).filter { it.isNotBlank() } else emptyList()

    private fun write(file: Path, lines: List<String>) {
        if (lines.isEmpty()) {
            Files.deleteIfExists(file)
            return
        }
        Files.createDirectories(file.parent)
        val next = file.resolveSibling("${file.fileName}.next")
        FileChannel.open(next, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE).use { channel ->
            channel.write(ByteBuffer.wrap(lines.joinToString("\n", postfix = "\n").encodeToByteArray()))
            channel.force(true)
        }
        Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    override fun toString(): String = "SeriesJournal"

    private companion object {
        const val PREPARED = "prepared"
        const val MADE = "made"
        val SESSION = Regex("[0-9a-f]{32}")
        val MODE = Regex("[a-z_]{1,20}")
    }
}
