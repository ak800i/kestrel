package dev.kestrel.customization.store

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Where a write of Kestrel's goes (spec 22.4.5): a new document at the item's path, or a published copy beside its file. */
@Serializable
enum class PublishTarget {
    @SerialName("path") PATH,

    @SerialName("copy") COPY,
}

/** A write's state (plan 8D): recorded before the write, and `written` once the read-back held the intended bytes. */
@Serializable
enum class WriteState {
    @SerialName("writing") WRITING,

    @SerialName("written") WRITTEN,
}

/**
 * The one document that Kestrel is writing, or wrote and that is still outstanding, for an item (spec 22.4.5): the
 * [revision] that it holds (null for an older copy that a scan found and took as Kestrel's), the [fingerprint] of the
 * bytes written, its [target], its [state], and, once the provider made it, its document [id] and the [name] below the
 * folder that the provider gave it. toString prints only kinds.
 */
@Serializable
data class PublishedDocument(
    val revision: String?,
    val fingerprint: String,
    val target: PublishTarget,
    val state: WriteState,
    val id: String? = null,
    val name: String? = null,
) {
    override fun toString(): String = "PublishedDocument($target, $state, made=${id != null})"
}

/**
 * What Kestrel wrote into the folder of the record [folder] for one item (spec 22.4.5; plan 8D), in the item's encrypted
 * payload: its one outstanding [document], and the fingerprints of the revisions that it [published] before, newest last,
 * at most [KEPT], so that a copy that the owner moved over the item's file is known as Kestrel's.
 */
@Serializable
data class ItemFolder(val folder: String, val document: PublishedDocument? = null, val published: List<String> = emptyList()) {
    /** Every fingerprint that Kestrel wrote for this item into this folder. */
    fun kestrels(): Set<String> = published.toSet() + listOfNotNull(document?.fingerprint)

    /** This record with [fingerprint] among the published ones, the oldest going first past [KEPT]. */
    fun publishing(fingerprint: String): ItemFolder = copy(published = (published - fingerprint + fingerprint).takeLast(KEPT))

    override fun toString(): String = "ItemFolder(document=$document, published=${published.size})"

    companion object {
        const val KEPT = 32
    }
}
