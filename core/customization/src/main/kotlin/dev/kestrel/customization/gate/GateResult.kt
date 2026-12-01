package dev.kestrel.customization.gate

import dev.kestrel.safety.SecretKind
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The write gate's result for a revision (spec 22.3.3), stored with each candidate, so each is a fixed word: it passes,
 * or its bytes are no text, or it holds a placeholder, or its front matter cannot be decoded, or the redactor found a
 * secret of [Secret.kind] (`SecretKind.tag`).
 */
@Serializable
sealed interface GateResult {
    val passes: Boolean

    @Serializable
    @SerialName("passes")
    data object Passes : GateResult {
        override val passes: Boolean get() = true
    }

    @Serializable
    @SerialName("not-text")
    data object NotText : GateResult {
        override val passes: Boolean get() = false
    }

    @Serializable
    @SerialName("placeholder")
    data object Placeholder : GateResult {
        override val passes: Boolean get() = false
    }

    /** A front matter that the parser itself cannot read, so that what another reader would decode from it is unknown. */
    @Serializable
    @SerialName("undecodable")
    data object Undecodable : GateResult {
        override val passes: Boolean get() = false
    }

    @Serializable
    @SerialName("secret")
    data class Secret(val kind: String) : GateResult {
        override val passes: Boolean get() = false

        /** The secret's kind, for "This file holds what looks like a one-time code."; null for a tag of a later version. */
        val secret: SecretKind? get() = SecretKind.entries.firstOrNull { it.tag == kind }
    }
}
