package dev.kestrel.customization.folder

import java.io.IOException

/**
 * One document of the folder as its provider lists it (spec 22.4.3): its id, its [name] in its folder, whether it is a
 * [directory], and its [size] and [modifiedMillis], each null when the provider does not report it. toString prints
 * neither the id nor the name.
 */
data class FolderEntry(val id: String, val name: String, val directory: Boolean, val size: Long?, val modifiedMillis: Long?) {
    override fun toString(): String = "FolderEntry(directory=$directory, size=${size != null}, time=${modifiedMillis != null})"
}

/** What a read of one document gave (spec 22.3.6): its bytes, at most the limit, or that it holds more. */
sealed interface DocumentBytes {
    class Whole(val bytes: ByteArray) : DocumentBytes {
        override fun toString(): String = "Whole(${bytes.size} bytes)"
    }

    data object TooLarge : DocumentBytes
}

/**
 * A new document that [FolderPort.create] made in this port's folder: its [id], and the [path] below the folder that the
 * provider gave it, which may differ from the one asked for when that was taken (spec 22.4.5). Only [FolderPort.write]
 * takes it, once, and only [FolderPort.deleteCreated] deletes it. toString prints neither.
 */
class Created(val id: String, val path: String) {
    override fun toString(): String = "Created"
}

/**
 * A probe that [FolderPort.createProbe] made and wrote (spec 22.4.2, check 4): its document ([created]), which
 * [FolderPort.deleteCreated] deletes, and its [bytes]. toString prints neither its id nor its bytes.
 */
class Probe(val created: Created, val bytes: ByteArray) {
    val id: String get() = created.id

    override fun toString(): String = "Probe(${bytes.size} bytes)"
}

/** What the folder's own document reports (spec 22.4.2, check 3). */
data class FolderFlags(val canCreate: Boolean)

/**
 * Why the folder cannot be used now (spec 22.4.2's states): its grant is gone ([Revoked]), its document is not found
 * ([Missing]: moved, renamed or deleted), or a query failed in another way ([Unavailable]). A failure of one file's read
 * is a plain [IOException] instead, which the scan lists for that file alone.
 */
sealed class FolderFailure(message: String, cause: Throwable?) : IOException(message, cause) {
    class Revoked(cause: Throwable? = null) : FolderFailure("Kestrel's grant for its folder is gone", cause)

    class Missing(cause: Throwable? = null) : FolderFailure("Kestrel's folder is not found", cause)

    class Unavailable(cause: Throwable? = null) : FolderFailure("Kestrel's folder could not be reached", cause)
}

/**
 * A grant that Kestrel holds on a picked tree (spec 22.4.2, B82): its address, and whether it allows reading and writing.
 * toString prints only the two flags.
 */
data class PersistedGrant(val uri: String, val read: Boolean, val write: Boolean) {
    override fun toString(): String = "PersistedGrant(read=$read, write=$write)"
}

/**
 * Kestrel's persisted grants (spec 22.4.2; B76, B82), which `:app`'s `SafGrants` implements with the `ContentResolver`
 * and the tests with `MemoryGrants`.
 */
interface GrantPort {
    /** Every grant that Kestrel holds now (`getPersistedUriPermissions`). */
    suspend fun persisted(): List<PersistedGrant>

    /** Takes the persistable grant on [uri] with only the flags that the picker's result gave, as Android's guide does. */
    suspend fun take(uri: String, read: Boolean, write: Boolean)

    /** Gives the grant on [uri] back (`releasePersistableUriPermission`). */
    suspend fun release(uri: String)
}

/**
 * Kestrel's access to one picked folder (main spec 22.10; plan 8D), which `:app`'s `SafFolder` implements with
 * `DocumentsContract` and the tests with `MemoryFolder`. It never writes over a document (D38, spec 22.4.5): no operation
 * opens a document that exists for writing; [write] takes only a [Created] that [create] of this object gave, once; and
 * the only documents that it deletes are those that [create] of this object made ([deleteCreated]): a [Probe], or a
 * document whose write Kestrel could not complete, such as its README (plan 8D, Task 6's review). Every operation is
 * cancellable, a read between its chunks too.
 */
interface FolderPort {
    /** The folder's own flags; a [FolderFailure] when its document cannot be queried. */
    suspend fun flags(): FolderFlags

    /** The children of the folder [folderId], or of the root for null; a [FolderFailure] when the provider cannot list it. */
    suspend fun children(folderId: String?): List<FolderEntry>

    /** Document [id]'s bytes, streamed and stopped at [limit] plus one byte; an [IOException] when this one file cannot be read. */
    suspend fun read(id: String, limit: Int): DocumentBytes

    /**
     * A new document at [path] below the folder with the type [mime], its folders made as needed, each a new document too;
     * nothing is written into it yet. The provider may give it another name when the name is taken.
     */
    suspend fun create(path: String, mime: String): Created

    /** Writes [bytes] into the new document [created], which this port made; a second write of it is refused. */
    suspend fun write(created: Created, bytes: ByteArray)

    /** A probe at the folder's root with a new hidden random name, with [bytes] written (spec 22.4.2, check 4). */
    suspend fun createProbe(bytes: ByteArray): Probe

    /** Deletes [created], which [create] of this port made; false when the provider would not. */
    suspend fun deleteCreated(created: Created): Boolean
}
