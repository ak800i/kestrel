package dev.kestrel.agent.goal

import dev.kestrel.agent.CallRule
import dev.kestrel.agent.SpokenList

data class ChecklistDraft(
    val id: String?,
    val text: String?,
    val state: ItemState,
    val step: Int? = null,
    val why: String? = null,
    val answer: Boolean? = null,
    val onSuccess: Boolean = false,
) {
    override fun toString(): String = "ChecklistDraft(id=$id, text=${text?.length} chars, state=$state, step=$step, why=${why?.length})"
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
    data class Saved(val state: ChecklistState, val sent: List<String>, val issues: List<Refused> = emptyList()) : ChecklistCheck

    data class Refused(val reason: String, val rule: CallRule, val step: Int? = null, val others: List<Refused> = emptyList()) : ChecklistCheck
}

object ChecklistRules {
    const val MAX_ITEMS = 20
    const val TEXT_LIMIT = 120

    fun check(
        drafts: List<ChecklistDraft>,
        state: ChecklistState?,
        steps: Set<Int>,
        step: Int,
        focus: String? = null,
        finishing: Boolean = false,
    ): ChecklistCheck {
        if (drafts.isEmpty() && focus == null) return ChecklistCheck.Refused("A call holds 1 to $MAX_ITEMS items.", CallRule.CHECKLIST_SIZE)
        if (drafts.size > MAX_ITEMS) return ChecklistCheck.Refused("A call holds at most $MAX_ITEMS edits.", CallRule.CHECKLIST_SIZE)
        return Changes(state ?: ChecklistState.atStart(Checklist(emptyList())), steps, step, finishing).applyEdits(drafts, focus)
    }

    private class Changes(val original: ChecklistState, val steps: Set<Int>, val step: Int, val finishing: Boolean) {
        private val items = original.checklist.items.associateByTo(linkedMapOf()) { it.id }
        private val issues = mutableListOf<ChecklistCheck.Refused>()
        private val added = original.added.toMutableMap()
        private val accepted = mutableMapOf<Int, String>()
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
            )
        }

        fun applyEdits(drafts: List<ChecklistDraft>, focus: String?): ChecklistCheck {
            val named = mutableSetOf<ChecklistDraft>()
            val edits = drafts.map(::resolved).filter { it.id == null || named.add(it) }
            val conflicts = edits.mapNotNull { it.id }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            conflicts.forEach { reject("The call names $it twice.", CallRule.CHECKLIST_NAMED_TWICE) }
            val doing = edits.filter { it.state == ItemState.DOING }
            val ambiguous = doing.size > 1 || doing.any { focus != null && it.id != focus }
            if (ambiguous) reject("At most one item may be doing.", CallRule.CHECKLIST_DOING)
            // Resolve existing closures first: they free space even for additions earlier in the same call.
            val changes = edits.withIndex().filterNot { it.value.id in conflicts || (ambiguous && it.value.state == ItemState.DOING) }
            changes.sortedBy { it.value.id == null || it.value.state.open }.forEach { (index, draft) ->
                edit(index, draft)
            }
            val selected = if (ambiguous) null else focus ?: accepted[edits.indexOfFirst { it.state == ItemState.DOING }]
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
            return ChecklistCheck.Saved(ChecklistState(result, next, added), accepted.toSortedMap().values.toList(), issues)
        }

        private fun edit(index: Int, draft: ChecklistDraft) {
            val id = draft.id ?: ChecklistItem.id(next)
            val before = items[id]
            if (draft.id != null && (before == null || ChecklistItem.number(id) >= original.nextId)) {
                return reject("$id is not in the checklist; leave id out for a new item.", CallRule.CHECKLIST_UNKNOWN_ID)
            }
            if (before == null && next > ChecklistItem.MAX_NUMBER) {
                return reject("The checklist has no ids left for a new item; send only the items that it holds.", CallRule.CHECKLIST_NO_IDS)
            }
            val text = draft.text ?: before?.text ?: return reject("A new item needs text.", CallRule.MISSING_ARGUMENT)
            if (before?.state == ItemState.DONE && text != before.text) return reject("$id is done, so its text cannot change.", CallRule.CHECKLIST_DONE_TEXT)
            if (before != null && draft.answer != null && before.answer != draft.answer) {
                return reject("$id cannot change whether it is an answer.", CallRule.CHECKLIST_ANSWER)
            }
            val item = ChecklistItem(id, text, draft.state, answer = before?.answer ?: draft.answer ?: false)
            val after = when (draft.state) {
                ItemState.DONE -> done(item, before, draft) ?: return
                ItemState.SKIPPED, ItemState.FAILED -> {
                    if (draft.why.isNullOrBlank()) return reject("$id is ${draft.state.wire}, so it needs why.", CallRule.CHECKLIST_NO_WHY)
                    item.copy(why = draft.why)
                }
                ItemState.TODO, ItemState.DOING -> item
            }
            val delta = after.openCount - (before?.openCount ?: 0)
            if (delta > 0 && open >= MAX_ITEMS) return reject("At most $MAX_ITEMS items may be open.", CallRule.CHECKLIST_OPEN_LIMIT)
            open += delta
            if (before == null) {
                added[id] = step
                next++
            }
            items[id] = after
            accepted[index] = id
        }

        private fun done(item: ChecklistItem, before: ChecklistItem?, draft: ChecklistDraft): ChecklistItem? {
            val id = item.id
            val proof = if (draft.onSuccess) step else draft.step
            val since = if (before == null) step else added[id]
            when {
                before?.state == ItemState.DONE && (proof == null || proof == before.step || draft.onSuccess) -> return before
                proof == null -> reject("$id is done, so it needs the step that did it.", CallRule.CHECKLIST_DONE_NO_STEP)
                finishing && draft.onSuccess && item.answer -> return item.copy(step = step)
                finishing && draft.onSuccess -> reject("$id needs earlier work; finish can complete only answer items.", CallRule.CHECKLIST_ANSWER)
                proof !in steps -> reject(
                    "Step $proof cannot mark $id done: name a step that acted on the screen without failing, a data step with a result or a step that the owner did.",
                    CallRule.CHECKLIST_DONE_STEP,
                    proof,
                )
                since != null && proof < since -> reject("Step $proof cannot mark $id done: $id was added at step $since, after it.", CallRule.CHECKLIST_DONE_EARLY, proof)
                else -> return item.copy(step = proof)
            }
            return null
        }

        private fun reject(reason: String, rule: CallRule, step: Int? = null) {
            issues += ChecklistCheck.Refused(reason, rule, step)
        }

        private val ChecklistItem.openCount: Int get() = if (state.open) 1 else 0
    }

    fun listed(ids: List<String>): String = SpokenList.of(ids)
}
