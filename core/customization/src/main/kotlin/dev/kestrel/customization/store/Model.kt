package dev.kestrel.customization.store

import dev.kestrel.customization.gate.GateResult
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom

/** An item's kind (spec 22.3.1), stored in the plain column `kind` by its fixed word. */
enum class ItemKind(val wire: String) {
    INSTRUCTIONS("instructions"),

    /** A memory file `memory/<name>.md` (plan 8E). */
    MEMORY("memory"),

    /** A structured `facts` item `memory/<name>.facts`, which only the store holds (spec 22.5.6; plan 8E). */
    FACTS("facts"),

    /** A skill's `skills/<name>/SKILL.md` (spec 22.6.1; plan 8F). */
    SKILL("skill"),

    /** A routine's `skills/<name>/routine.json` (spec 22.6.4; plan 8F). */
    ROUTINE("routine"),

    /** Any other file of a skill folder (spec 22.6.1; plan 8F). */
    SKILL_FILE("skill-file"),
    ;

    companion object {
        fun of(wire: String): ItemKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * An item's state, in the plain column `state`: in use, or deleted by the owner and kept only until the end of the
 * command that may have pinned it ("Changes to the design" of plan 8C).
 */
enum class ItemState(val wire: String) {
    ACTIVE("active"),
    DELETED("deleted"),
    ;

    companion object {
        fun of(wire: String): ItemState? = entries.firstOrNull { it.wire == wire }
    }
}

/** Where a revision or a candidate came from (spec 22.3.1), each a fixed word; 8D adds the folder, 8E the conversion. */
@Serializable
sealed interface Origin {
    /** Kestrel's own revision, as a suggestion that the owner accepted (plan 8H). */
    @Serializable
    @SerialName("kestrel")
    data object Kestrel : Origin

    /** The owner's edit in Kestrel's editor. */
    @Serializable
    @SerialName("owner-editor")
    data object OwnerEditor : Origin

    /** A file of Kestrel's folder that the scan read (plan 8D): a change, a new file, an edited copy or a deletion. */
    @Serializable
    @SerialName("folder")
    data object Folder : Origin

    /** The conversion of 1.1.0's memory (spec 22.5.6; plan 8E), by its domain's fixed word (`facts`, `route-notes`). */
    @Serializable
    @SerialName("conversion")
    data class Conversion(val domain: String) : Origin

    /** An import, by its number in this store and the name of the file or folder that the owner picked. */
    @Serializable
    @SerialName("import")
    data class Import(val number: Int, val name: String) : Origin {
        override fun toString(): String = "Import(number=$number, name=${name.length} chars)"
    }

    /**
     * A skill that the versatile model drafted after the owner's yes to its offer (spec 22.8.1; plan 8H, "Changes to the
     * design" 15), by the [name] that the draft gave it: a pending candidate's origin only, because its approval commits
     * Kestrel's own revision ([Kestrel]).
     */
    @Serializable
    @SerialName("drafted")
    data class Drafted(val name: String) : Origin {
        override fun toString(): String = "Drafted(name=${name.length} chars)"
    }

    /** Whether a revision of this origin brought bytes that exist outside the store: a folder's file or an import's (plan 8E). */
    val outside: Boolean get() = this == Folder || this is Import

    /**
     * Whether a group of this origin is staged by someone outside the store, whose [CandidateGroupSteps] must run at its
     * approval and its drop (plan 8H's whole-plan review): a drafted skill's, the learning loop's.
     */
    val needsGroupSteps: Boolean get() = this is Drafted
}

/**
 * How a commit sets its revision's privacy (spec 22.5.6 and 22.6.4; plan 8E), the one rule that every change of what is
 * approved keeps ([StoreWrite.commit]): [INHERIT] makes the revision private when the item's approved revision is private or
 * the write gate refuses its bytes; [PRIVATE] makes it private whatever they are (the conversion, and a memory or app file
 * that Kestrel makes). Nothing but [CustomizationStore.publish], the owner's explicit act, makes a private item public.
 */
enum class Privacy { INHERIT, PRIVATE }

/**
 * What a candidate proposes (plan 8D): a [CHANGE] of an item or a new file, the [DELETION] of an item whose file left the
 * folder, or an [INCOMPLETE_COPY] that Kestrel was writing when the write went wrong; each is its fixed word.
 */
@Serializable
enum class CandidateKind {
    @SerialName("change") CHANGE,

    @SerialName("deletion") DELETION,

    @SerialName("incomplete-copy") INCOMPLETE_COPY,
}

/**
 * One customization (spec 22.3.1): its stable [id], whose [path] may change, and its approved and previous revisions.
 * [outside] is the evidence of the bytes that exist outside the store for it (plan 8E, the second round of Task 11's
 * review, M2): the fingerprints of the revisions that came from a folder or an import, and of the bytes that a scan read in
 * the folder for it, newest last, at most [OUTSIDE_KEPT] besides those of the revisions that it holds. With plan 8D's
 * record of what Kestrel published ([ItemFolder.kestrels]), it tells which bytes can be in a folder when the item leaves
 * its path ([Decoded.leave]).
 */
class Item(
    val id: String,
    val kind: ItemKind,
    val state: ItemState,
    val changedMillis: Long,
    val path: String,
    val approved: String?,
    val previous: String?,
    val folder: ItemFolder? = null,
    val outside: List<String> = emptyList(),
) {
    override fun toString(): String =
        "Item(kind=$kind, state=$state, approved=${approved != null}, previous=${previous != null}, folder=${folder != null}, outside=${outside.size})"

    companion object {
        /** How many fingerprints of [outside] an item keeps besides those of its approved and previous revisions. */
        const val OUTSIDE_KEPT = 32
    }
}

/** One immutable version of an item (spec 22.3.1). toString prints only sizes and kinds. */
class Revision(
    val id: String,
    val item: String,
    val createdMillis: Long,
    val content: ByteArray,
    val fingerprint: String,
    val origin: Origin,
    val private: Boolean,
    val base: String?,
    /** The item's path when this revision was made, which a pin reads, so that a rename never changes what a pin holds. */
    val path: String,
) {
    override fun toString(): String = "Revision(content=${content.size} bytes, origin=$origin, private=$private)"
}

/**
 * A proposed revision that waits for the owner (spec 22.3.1): immutable, with its bytes as Kestrel staged them, its
 * fingerprint, origin and base (the approved revision that it was compared with), its path, and the write gate's result.
 * [item] is null for a new file; [importId] names its import.
 */
class Candidate(
    val id: String,
    val item: String?,
    val importId: String?,
    val createdMillis: Long,
    /**
     * Its place in the staging of its import or scan, which the review keeps (plan 8E): the rows of one transaction share
     * one time, so the time alone gives no order among them.
     */
    val index: Int,
    val bytes: ByteArray,
    val fingerprint: String,
    val origin: Origin,
    val base: String?,
    val path: String,
    val gate: GateResult,
    /** What it proposes. */
    val kind: CandidateKind = CandidateKind.CHANGE,
    /** The folder's file that it was read from, when that is not [path], such as a published copy that the owner edited. */
    val source: String? = null,
) {
    override fun toString(): String = "Candidate(bytes=${bytes.size}, origin=$origin, gate=$gate, kind=$kind, new=${item == null})"
}

/** A revision's or candidate's fingerprint: SHA-256, in lower-case hexadecimal (spec 22.3.1). */
object Fingerprint {
    fun of(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** Random 128-bit ids in hexadecimal, as the transcript's (spec 22.2.3). */
object Ids {
    private val random = SecureRandom()

    fun random(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
}
