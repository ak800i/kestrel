package dev.kestrel.customization.store

import dev.kestrel.agent.guidance.GuidancePin
import kotlinx.serialization.Serializable

/**
 * A change of the memory that a command made with the owner's yes (spec 22.5.2): the revision that it made of the item's
 * then approved one, [base], which is null for a new file. It holds no words of the memory: what the command added and
 * removed is the difference of the two.
 */
@Serializable
internal class OwnWrite(val base: String?, val revision: String) {
    override fun toString(): String = "OwnWrite(new=${base == null})"
}

/** An open command's pin as the store keeps it: the pinned [revisions], and the command's [own] writes, oldest first. */
internal class OpenPin(val revisions: List<String>, val own: List<OwnWrite> = emptyList()) {
    /** Every revision that the store keeps for the command. */
    val held: List<String> get() = revisions + own.flatMap { listOfNotNull(it.base, it.revision) }

    override fun toString(): String = "OpenPin(revisions=${revisions.size}, own=${own.size})"
}

/** The newest match belongs to this command; an equal older pin may remain after a restart. */
internal fun List<OpenPin>.indexOfPin(pin: GuidancePin): Int = indexOfLast { it.revisions == pin.revisions }
