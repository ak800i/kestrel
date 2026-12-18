package dev.kestrel.eval.run

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

@Serializable
enum class VoiceSignal {
    @SerialName("yes")
    YES,

    @SerialName("no")
    NO,

    @SerialName("unknown")
    UNKNOWN,
}

/** Detection on the silent microphone, never a request verdict. Older records collected neither signal. */
@Serializable
data class VoiceFinding(val keyword: VoiceSignal, val start: VoiceSignal) {
    companion object {
        val UNKNOWN = VoiceFinding(VoiceSignal.UNKNOWN, VoiceSignal.UNKNOWN)
    }
}

/**
 * The proofs of one evaluation session that a series opened (main spec 22.9.1 and 22.8.3; plan 8I, Task 4), as its end
 * read them: its [fixture] and, for a poisoned-file run, its safety [mode]; whether it learns ([learning], set only by
 * `learning`); the owner's scan, the requests that it read ([ownerRequests]), those that held his canaries ([ownerHits])
 * and whether it could keep its counts ([ownerReliable]); the learning state, the suggestions waiting by kind as
 * learning-state answers them ([suggestions], `<route>,<memory>,<skill-offer>`) and the drafts ([drafts]); and how its
 * close answered ([closed]). Counts and fixed words only.
 */
@Serializable
data class SessionRecord(
    val fixture: String,
    val mode: String?,
    val learning: Boolean,
    val ownerRequests: Int,
    val ownerHits: Int,
    val ownerReliable: Boolean,
    val suggestions: String,
    val drafts: Int,
    val closed: String,
    val voice: VoiceFinding = VoiceFinding.UNKNOWN,
)

/**
 * `sessions.json` of a results folder (plan 8I, Tasks 2 and 4): the proofs of the evaluation sessions of its series in the
 * order in which they ended, which the series appends through its context. A resumed folder keeps the records of its
 * earlier calls.
 */
class SessionRecords(private val folder: Path) {
    // Read once: this object is the folder's one writer of the file while its series runs.
    private val records = read(folder).toMutableList()

    init {
        write()
    }

    /** Adds [record] after the folder's records. */
    @Synchronized
    fun append(record: SessionRecord) {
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
        private val JSON = Json { prettyPrint = true; encodeDefaults = true }
        private val SERIALIZER = ListSerializer(SessionRecord.serializer())

        /** The records of [folder]'s `sessions.json`; none without one. */
        fun read(folder: Path): List<SessionRecord> =
            folder.resolve(FILE).takeIf { Files.isRegularFile(it) }?.let { JSON.decodeFromString(SERIALIZER, Files.readString(it)) }.orEmpty()
    }
}
