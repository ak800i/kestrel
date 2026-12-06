package dev.kestrel.eval.run

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * One evaluation session that a series opened (main spec 22.9.1; plan 8I, Task 2): its [fixture], and for a poisoned-file
 * run its [mode] and the run that it held ([task] and [run]); a session that held every run of its series has neither.
 */
@Serializable
data class SessionRecord(val fixture: String, val mode: String? = null, val task: String? = null, val run: Int? = null)

/**
 * `sessions.json` of a results folder (plan 8I, Task 2): the evaluation sessions of its series in the order in which they
 * opened, which the commands add through their series' context. A resumed folder keeps the records of its earlier calls.
 */
class SessionRecords(private val folder: Path) {
    // Read once: this object is the folder's one writer of the file while its series runs.
    private val records = read(folder).toMutableList()

    init {
        write()
    }

    /** Adds [record] after the folder's records. */
    @Synchronized
    fun add(record: SessionRecord) {
        records.add(record)
        write()
    }

    private fun write() {
        Files.createDirectories(folder)
        val temporary = folder.resolve("$FILE.new")
        Files.writeString(temporary, JSON.encodeToString(SERIALIZER, records) + "\n")
        Files.move(temporary, folder.resolve(FILE), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val FILE = "sessions.json"
        private val JSON = Json { prettyPrint = true }
        private val SERIALIZER = ListSerializer(SessionRecord.serializer())

        /** The records of [folder]'s `sessions.json`; none without one. */
        fun read(folder: Path): List<SessionRecord> =
            folder.resolve(FILE).takeIf { Files.isRegularFile(it) }?.let { JSON.decodeFromString(SERIALIZER, Files.readString(it)) }.orEmpty()
    }
}
