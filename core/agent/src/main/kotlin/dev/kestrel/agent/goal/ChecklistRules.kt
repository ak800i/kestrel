package dev.kestrel.agent.goal

import dev.kestrel.agent.CallRule
import dev.kestrel.agent.SpokenList

/**
 * One edit of a call: an item's [id], or none for a new item, which its [entry] names, its 1-based place in the call's
 * array; [onSuccess] is an id of `completes`, which the call's own result proves.
 */
data class ChecklistDraft(
    val id: String?,
    val text: String?,
    val state: ItemState,
    val step: Int? = null,
    val why: String? = null,
    val answer: Boolean? = null,
    val onSuccess: Boolean = false,
    val entry: Int? = null,
) {
    override fun toString(): String = "ChecklistDraft(id=$id, text=${text?.length} chars, state=$state, step=$step, why=${why?.length}, entry=$entry)"
}

/** Step numbers restart on resume. Only items added in this run have a lower bound in [added]. */
data class ChecklistState(val checklist: Checklist, val nextId: Int, val added: Map<String, Int>) {
    init {
        require(checklist.items.all { ChecklistItem.number(it.id) < nextId }) { "nextId must come after every id of the checklist" }
    }

    override fun toString(): String = "ChecklistState(checklist=$checklist, nextId=$nextId, added=${added.size})"

    companion object {
        fun atStart(checklist: Checklist): ChecklistState =
            ChecklistState(checklist, (checklist.items.maxOfOrNull { ChecklistItem.number(it.id) } ?: 0) + 1, emptyMap())
    }
}

/** Only fixed sentences, validated ids and step numbers may enter the result. */
sealed interface ChecklistCheck {
    /** [assigned] gives each new item's id by its entry in the call. */
    data class Saved(val state: ChecklistState, val sent: List<String>, val issues: List<Refused> = emptyList(), val assigned: Map<Int, String> = emptyMap()) : ChecklistCheck

    data class Refused(val reason: String, val rule: CallRule, val step: Int? = null, val others: List<Refused> = emptyList()) : ChecklistCheck
}

object ChecklistRules {
    const val MAX_ITEMS = 20
    const val TEXT_LIMIT = 120

    /**
     * Applies [drafts] to [state]; [rejected] are the ids of entries that the call's decoder refused, whose other edits are
     * left out, as conflicting edits are (spec 11.4). A draft without an [ChecklistDraft.entry] is numbered by its place.
     */
    fun check(
        drafts: List<ChecklistDraft>,
        state: ChecklistState?,
        steps: Set<Int>,
        step: Int,
        focus: String? = null,
        finishing: Boolean = false,
        rejected: Set<String> = emptySet(),
    ): ChecklistCheck {
        if (drafts.isEmpty() && focus == null) return ChecklistCheck.Refused("A call holds 1 to $MAX_ITEMS items.", CallRule.CHECKLIST_SIZE)
        if (drafts.size > MAX_ITEMS) return ChecklistCheck.Refused("A call holds at most $MAX_ITEMS edits.", CallRule.CHECKLIST_SIZE)
        val numbered = drafts.mapIndexed { index, draft -> if (draft.id == null && draft.entry == null) draft.copy(entry = index + 1) else draft }
        return Changes(state ?: ChecklistState.atStart(Checklist(emptyList())), steps, step, finishing).applyEdits(numbered, focus, rejected)
    }

    // One edit as the call requested its result: [draft] resolved against the item, [index] its place among the drafts,
    // [completes] whether it came from completes.
    private class Edit(val index: Int, val draft: ChecklistDraft, val completes: Boolean)

    // How a result names an item: by its id, or a new item, which gets its id only when it is accepted, by its entry.
    private class Named(id: String?, entry: Int?) {
        val start = id ?: "Entry $entry"
        val inside = id ?: "entry $entry"
    }

    private sealed interface Proof {
        data class Step(val step: Int) : Proof

        data object Kept : Proof

        data class No(val refusal: ChecklistCheck.Refused) : Proof
    }

    private class Changes(val original: ChecklistState, val steps: Set<Int>, val step: Int, val finishing: Boolean) {
        private val items = original.checklist.items.associateByTo(linkedMapOf()) { it.id }
        private val issues = mutableListOf<ChecklistCheck.Refused>()
        private val added = original.added.toMutableMap()
        private val accepted = mutableMapOf<Int, String>()
        private val assigned = mutableMapOf<Int, String>()
        private val conflicts = mutableSetOf<String>()
        private var next = original.nextId
        private var open = original.checklist.open.size

        // Compare the requested results, not whether the model repeated the text or supplied the action's number.
        private fun resolved(edit: ChecklistDraft): ChecklistDraft {
            val before = items[edit.id] ?: return edit
            val bind = edit.onSuccess && !finishing && step in steps && before.state != ItemState.DONE
            return edit.copy(
                text = edit.text ?: before.text,
                answer = edit.answer ?: before.answer,
                step = if (bind) step else edit.step,
                onSuccess = edit.onSuccess && !bind,
                entry = null,
            )
        }

        fun applyEdits(drafts: List<ChecklistDraft>, focus: String?, rejected: Set<String>): ChecklistCheck {
            val all = drafts.mapIndexed { index, draft -> Edit(index, resolved(draft), draft.onSuccess) }
            val edits = all.filter { it.draft.id == null } +
                all.filter { it.draft.id != null }.groupBy { it.draft.id!! }.flatMap { (id, group) -> reduce(id, group, rejected) }
            val doing = edits.filter { it.draft.state == ItemState.DOING }
            // A focus on an item that the same call closes is the state before the action, which another item's doing replaces.
            val target = focus?.takeUnless { id -> edits.any { it.draft.id == id && closes(it.draft) } }
            val ambiguous = doing.size > 1 || doing.any { target != null && it.draft.id != target }
            if (ambiguous) reject("At most one item may be doing.", CallRule.CHECKLIST_DOING)
            // Resolve existing closures first: they free space even for additions earlier in the same call.
            val changes = edits.filterNot { ambiguous && it.draft.state == ItemState.DOING }
            changes.sortedBy { it.draft.id == null || it.draft.state.open }.forEach(::edit)
            val selected = if (ambiguous) null else target ?: doing.firstOrNull()?.let { accepted[it.index] } ?: focus
            if (selected != null) {
                val closedHere = selected in accepted.values && items[selected]?.state?.open == false
                if (selected in conflicts || (items[selected]?.state?.open != true && !closedHere)) {
                    reject("Focus must name one open item.", CallRule.CHECKLIST_DOING)
                } else if (!closedHere) {
                    items.replaceAll { id, item ->
                        when {
                            id == selected -> item.copy(state = ItemState.DOING)
                            item.state == ItemState.DOING -> item.copy(state = ItemState.TODO)
                            else -> item
                        }
                    }
                }
            }
            val result = Checklist(items.values.toList())
            if (result == original.checklist && issues.isNotEmpty()) return issues.first().copy(others = issues.drop(1))
            return ChecklistCheck.Saved(ChecklistState(result, next, added), accepted.toSortedMap().values.toList(), issues, assigned.toSortedMap())
        }

        /**
         * The one outcome that [group], the call's edits of [id], requests, or none when they conflict. A done edit by a step
         * and `completes` are one closing, by the edit's step when that step proves it; a todo or doing edit without another
         * change is the item's state before the action, which a closing that holds replaces, and which stays when none holds.
         */
        private fun reduce(id: String, group: List<Edit>, rejected: Set<String>): List<Edit> {
            if (id in rejected) return conflict(id, "An edit of $id in this call is malformed, so $id stays as it was; send $id once.")
            val distinct = group.distinctBy { it.draft }
            val before = items[id]
            if (distinct.size == 1 || before == null) return distinct.take(1)
            val closes = distinct.filter { it.draft.state == ItemState.DONE }
            val opens = distinct.filter { it.draft.state.open && it.draft.text == before.text && it.draft.answer == before.answer }
            if (distinct.size > closes.size + opens.size) {
                return conflict(id, if (closes.any { it.completes }) "The call gives $id another change beside completes; send $id only in completes." else different(id))
            }
            val proofs = closes.associateWith { proof(before, it.draft, Named(id, null), before.answer) }
            val explicit = closes.filter { !it.completes && proofs.getValue(it) !is Proof.No }
            val outcomes = explicit.map { (proofs.getValue(it) as? Proof.Step)?.step ?: before.step }.distinct()
            if (outcomes.size > 1) {
                val named = explicit.mapNotNull { it.draft.step }.distinct().sorted()
                return conflict(id, "The call marks $id done by steps ${SpokenList.of(named.map(Int::toString))}; send $id once, with the step that did it.")
            }
            val holds = explicit.firstOrNull() ?: closes.firstOrNull { proofs.getValue(it) !is Proof.No }
            if (holds != null) return listOf(holds)
            // No closing holds: the state before the action stays, and the closing's refusal says why.
            if (opens.size > 1) return conflict(id, different(id))
            return listOf(closes.firstOrNull { !it.completes } ?: closes.first()) + opens
        }

        private fun different(id: String) = "The call gives $id two different changes; send one edit for $id."

        // Whether [draft] closes its existing item, by the same proof and reason that [edit] checks.
        private fun closes(draft: ChecklistDraft): Boolean {
            val before = items[draft.id] ?: return false
            return when (draft.state) {
                ItemState.DONE -> proof(before, draft, Named(before.id, null), before.answer) !is Proof.No
                ItemState.SKIPPED, ItemState.FAILED -> !draft.why.isNullOrBlank()
                ItemState.TODO, ItemState.DOING -> false
            }
        }

        private fun conflict(id: String, reason: String): List<Edit> {
            conflicts += id
            reject(reason, CallRule.CHECKLIST_NAMED_TWICE)
            return emptyList()
        }

        private fun edit(edit: Edit) {
            val draft = edit.draft
            val id = draft.id ?: ChecklistItem.id(next)
            val name = Named(draft.id, draft.entry)
            val before = items[draft.id]
            if (draft.id != null && (before == null || ChecklistItem.number(id) >= original.nextId)) {
                return reject("$id is not in the checklist; leave id out for a new item.", CallRule.CHECKLIST_UNKNOWN_ID)
            }
            if (before == null && next > ChecklistItem.MAX_NUMBER) {
                return reject("The checklist has no ids left for a new item; send only the items that it holds.", CallRule.CHECKLIST_NO_IDS)
            }
            val text = draft.text ?: before?.text ?: return reject("${name.start} is a new item, so it needs text.", CallRule.MISSING_ARGUMENT)
            if (before?.state == ItemState.DONE && text != before.text) return reject("$id is done, so its text cannot change.", CallRule.CHECKLIST_DONE_TEXT)
            if (before != null && draft.answer != null && before.answer != draft.answer) {
                return reject("$id cannot change whether it is an answer.", CallRule.CHECKLIST_ANSWER)
            }
            val item = ChecklistItem(id, text, draft.state, answer = before?.answer ?: draft.answer ?: false)
            val after = when (draft.state) {
                ItemState.DONE -> when (val proof = proof(before, draft, name, item.answer)) {
                    Proof.Kept -> before!!
                    is Proof.Step -> item.copy(step = proof.step)
                    is Proof.No -> return reject(proof.refusal)
                }
                ItemState.SKIPPED, ItemState.FAILED -> {
                    if (draft.why.isNullOrBlank()) return reject("${name.start} is ${draft.state.wire}, so it needs why.", CallRule.CHECKLIST_NO_WHY)
                    item.copy(why = draft.why)
                }
                ItemState.TODO, ItemState.DOING -> item
            }
            val delta = after.openCount - (before?.openCount ?: 0)
            if (delta > 0 && open >= MAX_ITEMS) return reject("At most $MAX_ITEMS items may be open.", CallRule.CHECKLIST_OPEN_LIMIT)
            open += delta
            if (before == null) {
                added[id] = step
                draft.entry?.let { assigned[it] = id }
                next++
            }
            items[id] = after
            accepted[edit.index] = id
        }

        // Whether [draft] may mark the item [name] done: [before] is the item, or null for a new one.
        private fun proof(before: ChecklistItem?, draft: ChecklistDraft, name: Named, answer: Boolean): Proof {
            val proof = if (draft.onSuccess) step else draft.step
            val since = if (before == null) step else added[before.id]
            fun no(reason: String, rule: CallRule, step: Int? = null) = Proof.No(ChecklistCheck.Refused(reason, rule, step))
            return when {
                before?.state == ItemState.DONE && (proof == null || proof == before.step || draft.onSuccess) -> Proof.Kept
                proof == null -> no("${name.start} is done, so it needs the step that did it.", CallRule.CHECKLIST_DONE_NO_STEP)
                finishing && draft.onSuccess && answer -> Proof.Step(step)
                finishing && draft.onSuccess -> no("${name.start} needs earlier work; finish can complete only answer items.", CallRule.CHECKLIST_ANSWER)
                proof !in steps -> no(
                    "Step $proof cannot mark ${name.inside} done: name a step that acted on the screen without failing, a data step with a result or a step that the owner did.",
                    CallRule.CHECKLIST_DONE_STEP,
                    proof,
                )
                since != null && proof < since -> no("Step $proof cannot mark ${name.inside} done: ${name.inside} was added at step $since, after it.", CallRule.CHECKLIST_DONE_EARLY, proof)
                else -> Proof.Step(proof)
            }
        }

        private fun reject(reason: String, rule: CallRule, step: Int? = null) = reject(ChecklistCheck.Refused(reason, rule, step))

        private fun reject(refusal: ChecklistCheck.Refused) {
            issues += refusal
        }

        private val ChecklistItem.openCount: Int get() = if (state.open) 1 else 0
    }

    fun listed(ids: List<String>): String = SpokenList.of(ids)
}
