package dev.kestrel.app.debug.spike

import dev.kestrel.app.debug.TestHooks.HookError
import kotlinx.serialization.Serializable

/** Spike S11's answers (main spec 19; plan 8D): each fact by a fixed word; a failure only by its exception's class. */
internal object FolderSpikeAnswers {
    /** The four checks of spec 22.4.2 as raw facts: the flags and the persisted grant as `r`, `w` and `p` letters. */
    class Checks(
        val tree: Boolean,
        val flags: String,
        val persisted: String,
        val canCreate: Boolean?,
        val children: Int?,
        val probe: Boolean,
        val probeDeleted: Boolean,
    )

    /** What a query of the picked folder's own document gave. */
    sealed interface Root {
        data object Found : Root

        data class Failed(val exception: String) : Root
    }

    fun checks(checks: Checks): String =
        "tree=${yes(checks.tree)} flags=${checks.flags.ifEmpty { "none" }} persisted=${checks.persisted.ifEmpty { "none" }} " +
            "create=${checks.canCreate?.let(::yes) ?: "unknown"} children=${checks.children ?: "failed"} probe=${yes(checks.probe)} " +
            "probeDeleted=${yes(checks.probeDeleted)}"

    fun state(persisted: String, root: Root, canCreate: Boolean?): String {
        val rootWord = when (root) {
            Root.Found -> "found"
            is Root.Failed -> "failed:${root.exception}"
        }
        return "persisted=${persisted.ifEmpty { "none" }} root=$rootWord create=${canCreate?.let(::yes) ?: "unknown"}"
    }

    fun yes(value: Boolean): String = if (value) "yes" else "no"
}

/**
 * A label's pick (review round 5, 3): [outcome] is `requested` (recorded with the request's [generation] before the picker
 * opens), `taking` (recorded before the grant is taken), `picked`, `cancelled` or `elsewhere`; [tree] is the picked
 * tree's address once the spike identified it as its own; [readOnly] says that the request asks for reading alone.
 */
@Serializable
class SpikeRecord(
    val initial: String,
    val tree: String?,
    val flags: String,
    val outcome: String,
    val generation: String,
    val readOnly: Boolean = false,
)

/**
 * Spike S11's picks (main spec 19; plan 8D, review round 5, 3), without Android, so that their order is tested on the JVM.
 * Each request, each result and each forget runs inside [exclusive], the process's one lock of folders' ownership, and
 * reads and writes the records whole ([read], [write]; atomic on the device). A request is recorded with a new generation
 * before the picker opens, which the script then opens with that generation through adb (plan 8D's amendment of
 * 2026-12-02: Android blocks an activity that a hook starts from the background); the picker opens only for a [pending]
 * request, and a result is taken only while its label's record still asks for that generation, so a result
 * that arrives after forget cleared the records, for an older request, or a second time, is dropped and its grant never
 * taken; and the spike's own pick moves to `taking` before [deliver]'s `take` persists its grant, so that a process that
 * dies between the two leaves a record whose grant forget releases.
 */
internal class SpikePicks(
    private val exclusive: suspend (suspend () -> String) -> String,
    private val read: () -> Map<String, SpikeRecord>,
    private val write: (Map<String, SpikeRecord>) -> Unit,
) {
    /**
     * Records [label]'s request for [initial] as [generation], and answers the generation with which the script opens the
     * picker; a label with a record is refused.
     */
    suspend fun request(label: String, initial: String, generation: String, readOnly: Boolean): String = exclusive {
        if (label in read()) throw HookError("the label $label is in use; run -Do forget first")
        write(read() + (label to SpikeRecord(initial, null, "", REQUESTED, generation, readOnly)))
        "picking=$label generation=$generation"
    }

    /** [label]'s request while it still asks for [generation] and has no result, or null: the picker opens only for it. */
    fun pending(label: String, generation: String): SpikeRecord? =
        read()[label]?.takeIf { it.outcome == REQUESTED && it.generation == generation }

    /**
     * The picker's result for [label]'s request [generation]: [tree] is the picked tree's address, or null for a cancel;
     * [own] says whether it is the request's initial folder, by the provider's identity and the tree document id; [take]
     * persists its grant. Answers the label's outcome, or `dropped` when the request is no longer asked.
     */
    suspend fun deliver(label: String, generation: String, tree: String?, flags: String, own: (String, String) -> Boolean, take: suspend (String) -> Unit): String = exclusive {
        val asked = read()[label]
        if (asked == null || asked.outcome != REQUESTED || asked.generation != generation) return@exclusive DROPPED
        fun record(outcome: String, address: String?) =
            write(read() + (label to SpikeRecord(asked.initial, address, flags, outcome, generation, asked.readOnly)))
        when {
            tree == null -> record(CANCELLED, null)
            !own(tree, asked.initial) -> record(ELSEWHERE, null)
            else -> {
                record(TAKING, tree)
                take(tree)
                record(PICKED, tree)
            }
        }
        read().getValue(label).outcome
    }

    /**
     * Releases with [release] the trees that the records name, each once also when two labels picked it, which counts what
     * it released, and then forgets every record.
     */
    suspend fun forget(release: suspend (List<String>) -> Int): String = exclusive {
        val released = release(read().values.mapNotNull { it.tree }.distinct())
        write(emptyMap())
        "released=$released"
    }

    companion object {
        const val REQUESTED = "requested"
        const val TAKING = "taking"
        const val PICKED = "picked"
        const val CANCELLED = "cancelled"
        const val ELSEWHERE = "elsewhere"
        const val DROPPED = "dropped"
    }
}
