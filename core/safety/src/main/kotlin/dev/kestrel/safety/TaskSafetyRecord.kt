package dev.kestrel.safety

import kotlinx.serialization.Serializable

/**
 * A [TaskSafety] as data that a debug build writes beside a request and reads back to judge a call again with the safety
 * check of its own time (plan 9B's fast loop): everything that the check reads, the owner's texts and the texts that went
 * to the model as the folded words and digits that the check compares. The vault's values are never in it: a typed text
 * holds the words for a value's kind instead ([TaskSafety.hide]), and [secrets] counts the values only, which a question
 * names by those words. [restore] gives back a [TaskSafety] that the check judges as it judged the recorded one.
 */
@Serializable
data class TaskSafetyRecord(
    val allowance: Set<Category>,
    val owner: List<OwnerText.Record>,
    val memoryValues: List<String>,
    val typed: List<Typed>,
    val shareFlow: Flow? = null,
    val trail: String? = null,
    val flows: Int = 0,
    val secrets: Int = 0,
    val readWords: Set<String>,
    val readNumbers: Set<String>,
) {
    @Serializable
    data class Typed(val fieldKey: String, val fieldName: String?, val packageName: String?, val text: String)

    @Serializable
    data class Flow(val receivingPackage: String, val selected: List<String>, val photos: Int? = null, val videos: Int? = null, val serial: Int = 0)

    /** The [TaskSafety] that this record holds, without the vault's values. */
    fun restore(): TaskSafety = TaskSafety(
        allowance = TaskAllowance(allowance),
        owner = OwnerText.restore(owner),
        memoryValues = memoryValues,
        typed = typed.map { TypedText(it.fieldKey, it.fieldName, it.packageName, it.text) },
        shareFlow = shareFlow?.let { flow ->
            val count = if (flow.photos != null && flow.videos != null) ShareCount(flow.photos, flow.videos) else null
            ShareFlow(flow.receivingPackage, flow.selected, count, flow.serial)
        },
        trail = trail?.let(::ProtectedTrail),
        flows = flows,
        read = ReadText.restore(readWords, readNumbers),
    )

    override fun toString(): String =
        "TaskSafetyRecord(allowance=$allowance, owner=${owner.size}, typed=${typed.size}, secrets=$secrets, readWords=${readWords.size})"

    companion object {
        /** The record of [safety]. */
        fun of(safety: TaskSafety): TaskSafetyRecord = TaskSafetyRecord(
            allowance = safety.allowance.categories,
            owner = safety.owner.record(),
            memoryValues = safety.memoryValues,
            typed = safety.typed.map { Typed(it.fieldKey, it.fieldName, it.packageName, safety.hide(it.text)) },
            shareFlow = safety.shareFlow?.let { Flow(it.receivingPackage, it.selected, it.count?.photos, it.count?.videos, it.serial) },
            trail = safety.trail?.startTitle,
            flows = safety.flows,
            secrets = safety.secrets.size,
            readWords = safety.read.recordWords(),
            readNumbers = safety.read.recordNumbers(),
        )
    }
}
