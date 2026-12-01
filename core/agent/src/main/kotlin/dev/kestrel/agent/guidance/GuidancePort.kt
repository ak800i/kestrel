package dev.kestrel.agent.guidance

import kotlinx.serialization.Serializable

/**
 * The owner's approved instructions as one command pinned them (spec 22.5; plan 8C), which `:core:customization`'s
 * `StoreGuidance` gives from the command's pin and `:app` binds per round. A pending candidate never reaches it (D39). It
 * grows with each domain's plan: memory with 8E, skills with 8F (main spec 22.10).
 */
interface GuidancePort {
    /**
     * Every pinned instructions file that Kestrel can use, in the store's order (`instructions/kestrel-instructions.md`
     * first, then by path), each with its decoded text; files that are "Not used" are left out.
     */
    suspend fun instructions(): List<InstructionFile>
}

/** The guidance of a round without customizations: "save that as", the stand-in round and tests. */
object NoGuidance : GuidancePort {
    override suspend fun instructions(): List<InstructionFile> = emptyList()
}

/**
 * One pinned instructions file (spec 22.3.5 and 22.5.3): its [path] and [revision], its [name] (the front matter's, or
 * the file's name), its [description], where it [applies], and its [text]: the body without front matter, decoded (spec
 * 22.3.3), which the run redacts once as it enters. toString prints only kinds and lengths.
 */
class InstructionFile(
    val path: String,
    val revision: String,
    val name: String,
    val description: String?,
    val applies: Applies,
    val text: String,
) {
    val reference: GuidanceReference get() = GuidanceReference(path, revision)

    override fun toString(): String =
        "InstructionFile(path=${path.length} chars, name=${name.length} chars, description=${description?.length}, applies=$applies, text=${text.length} chars)"
}

/** Where a file applies (spec 22.5.3): always (`applyTo: '**'`), in its scopes, or on demand through `skill`. */
sealed interface Applies {
    data object Always : Applies

    data class Scoped(val scopes: List<GuidanceScope>) : Applies {
        override fun toString(): String = "Scoped(${scopes.size})"
    }

    data object OnDemand : Applies
}

/** A file that entered a request, by its path and revision (spec 22.2.1's references). toString prints only lengths. */
@Serializable
data class GuidanceReference(val path: String, val revision: String) {
    override fun toString(): String = "GuidanceReference(path=${path.length} chars)"
}
