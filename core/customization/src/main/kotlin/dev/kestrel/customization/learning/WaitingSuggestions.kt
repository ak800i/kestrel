package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.customization.routes.SuggestionEdit
import dev.kestrel.customization.routes.SuggestionEditing
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.store.WaitingRow

/**
 * One kind's rules in the ledger of waiting suggestions (spec 22.8.1; plan 8H, "Changes to the design" 22): its own row
 * ([stored], [store]), how a verified task's drafts [D] become waiting suggestions [W] ([propose], given the kind's
 * suggestions that wait and the rejected fingerprints), what Accept writes ([accept]), what Edit gives the editor
 * ([edit]), and the fingerprint by which a rejection keeps it away ([fingerprint], whose hash input starts with the
 * kind's own word, so that no two kinds' inputs are equal). Every call runs inside the ledger's transaction.
 */
internal interface SuggestionKindRules<D, W : WaitingRow> {
    /** The kind's waiting suggestions as its row holds them, passed ones too. */
    fun stored(read: Decoded): List<W>

    /** Keeps [waiting] as the kind's row, which goes when none waits. */
    fun store(write: StoreWrite, waiting: List<W>)

    fun ref(waiting: W): SuggestionRef

    /** The new suggestions that [drafts] make, beside the kind's [waiting] ones and none whose fingerprint is [rejected]. */
    fun propose(write: StoreWrite, drafts: List<D>, waiting: List<W>, rejected: Set<String>): List<W>

    fun accept(write: StoreWrite, waiting: W): SuggestionOutcome

    fun edit(write: StoreWrite, waiting: W): SuggestionEdit

    fun fingerprint(waiting: W): String
}

/**
 * The one ledger of the suggestions that wait for the owner (spec 22.8.1 and 22.5.7; plan 8H, "Changes to the design"
 * 22), for every kind of [kinds]: a suggestion waits [LIFETIME_MILLIS] from its creation and then goes; [answer] and
 * [edit] find one by its id across the kinds' rows; Reject keeps its fingerprint in the shared `rejected-suggestions` set,
 * which plan 8E's route fingerprints are part of; [pending] lists them, oldest first. Each kind supplies only its rules
 * ([SuggestionKindRules]). Every call runs inside one transaction of its caller.
 */
internal class WaitingSuggestions(private val kinds: List<SuggestionKindRules<*, *>>) {
    /** [drafts] proposed by [rules]' kind: the suggestions that they made, which wait from now on. */
    fun <D, W : WaitingRow> propose(write: StoreWrite, rules: SuggestionKindRules<D, W>, drafts: List<D>): List<SuggestionRef> {
        val waiting = live(write.read, rules)
        val made = rules.propose(write, drafts, waiting, rejected(write.read))
        rules.store(write, waiting + made)
        return made.map(rules::ref)
    }

    /** The owner's [answer] to suggestion [id], of whatever kind; [SuggestionOutcome.Gone] when none waits by that id. */
    fun answer(write: StoreWrite, id: String, answer: SuggestionAnswer): SuggestionOutcome =
        kinds.firstNotNullOfOrNull { answered(write, it, id, answer) } ?: SuggestionOutcome.Gone

    /**
     * "Edit" on suggestion [id]: its kind's edit, which the suggestion leaves the ledger for only when [takes] accepts it;
     * otherwise it still waits.
     */
    fun edit(write: StoreWrite, id: String, takes: (SuggestionEdit) -> Boolean): SuggestionEditing =
        kinds.firstNotNullOfOrNull { edited(write, it, id, takes) } ?: SuggestionEditing.Gone

    /** The suggestions of every kind that wait at [read]'s time, oldest first. */
    fun pending(read: Decoded): List<SuggestionRef> = kinds.flatMap { listed(read, it) }.sortedBy { it.first }.map { it.second }

    private fun <W : WaitingRow> answered(write: StoreWrite, rules: SuggestionKindRules<*, W>, id: String, answer: SuggestionAnswer): SuggestionOutcome? {
        val waiting = live(write.read, rules)
        val suggestion = waiting.firstOrNull { it.id == id } ?: return null
        rules.store(write, waiting - suggestion)
        return when (answer) {
            SuggestionAnswer.REJECT -> {
                val rejected = rejected(write.read) + rules.fingerprint(suggestion)
                write.tables.putUsage(UsageRow(UsageIds.REJECTED, RowCodec.rejectedPayload(RowCodec.RejectedSuggestions(rejected.sorted()))))
                SuggestionOutcome.Rejected
            }
            SuggestionAnswer.ACCEPT -> rules.accept(write, suggestion)
        }
    }

    private fun <W : WaitingRow> edited(write: StoreWrite, rules: SuggestionKindRules<*, W>, id: String, takes: (SuggestionEdit) -> Boolean): SuggestionEditing? {
        val waiting = live(write.read, rules)
        val suggestion = waiting.firstOrNull { it.id == id } ?: return null
        val edit = rules.edit(write, suggestion)
        if (!takes(edit)) return SuggestionEditing.Waits(edit)
        rules.store(write, waiting - suggestion)
        return SuggestionEditing.Taken(edit)
    }

    private fun <W : WaitingRow> listed(read: Decoded, rules: SuggestionKindRules<*, W>): List<Pair<Long, SuggestionRef>> =
        live(read, rules).map { it.created to rules.ref(it) }

    // The kind's suggestions that have not passed their 7 days at this transaction's time.
    private fun <W : WaitingRow> live(read: Decoded, rules: SuggestionKindRules<*, W>): List<W> = rules.stored(read).filter { it.created + LIFETIME_MILLIS >= read.now }

    private fun rejected(read: Decoded): Set<String> = read.tables.usage(UsageIds.REJECTED)?.payload?.let(RowCodec::rejected)?.rejected.orEmpty().toSet()

    override fun toString(): String = "WaitingSuggestions(kinds=${kinds.size})"

    companion object {
        /** A suggestion waits 7 days (spec 22.8.1). */
        const val LIFETIME_MILLIS = 7L * 24 * 60 * 60 * 1000

        /** A rejection's fingerprint: the SHA-256 of [input], which starts with its kind's own word (plan 8H, decision 22). */
        fun fingerprint(input: String): String = Fingerprint.of(input.encodeToByteArray())
    }
}
