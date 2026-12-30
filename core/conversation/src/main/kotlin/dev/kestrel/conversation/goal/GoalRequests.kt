package dev.kestrel.conversation.goal

import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.observe.QuotedTexts
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.context.ContextBlock
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.RecordRef
import dev.kestrel.conversation.model.toSteer
import dev.kestrel.safety.Category
import java.time.ZoneId

/**
 * One round to run (design 7.1 and 7.6 of sub-project 7): the goal's [record] as it is now, the conversation's [earlier]
 * records (oldest first, the older ones condensed), the owner's [text] of a first round, the [resume] cause of a later
 * one, the conversation's fixed [testMode], when it was continued, the round's [limits], the debug hook's [options], the
 * goal's own record for the search ([self]), the phone's [zone], how many of the record's steering lines still wait in
 * the goal's inbox ([waiting]), which the run takes before its first step, and [stored], which returns once the store
 * holds every write of the conversation queued before the call (the engine's writer), so that each search of the round
 * sees them. [model] is the conversation's model choice when the round starts (spec 22.2.6; plan 8B). toString prints no
 * words. [waitsUntil] is when the wait for a time ends that a resumed goal was in, on the wall clock (main spec 11.7).
 */
class RoundPlan(
    val record: CommandRecord,
    val earlier: List<CommandRecord>,
    val text: String,
    val resume: ResumeCause?,
    val testMode: Boolean,
    val continuedAtWall: Long?,
    val limits: GoalLimits,
    val options: Map<String, String>,
    val self: RecordRef,
    val zone: ZoneId,
    val waiting: Int,
    val stored: suspend () -> Unit,
    val model: ModelChoice,
    val waitsUntil: Long? = null,
) {
    override fun toString(): String = "RoundPlan(record=${record.number}, earlier=${earlier.size}, resume=$resume, testMode=$testMode, waiting=$waiting)"
}

/**
 * A round's `TaskRequest` (design 7.1, 7.6, 8.4 and 12.1 of sub-project 7; plan 7A's "Interfaces for 7B"). Every round
 * names the skill that the owner started the command with by its `/`, from its record (spec 22.6.3; plan 8F). A first
 * round gets the owner's words (after a skill's `/`, only the task after its name: spec 22.5.4; plan 8F, fix 93), the
 * records block of the earlier commands, their owner's words (requests, answers and steering) and their allowance. A
 * resumed round's text is the goal's first command as its record holds it, with its checklist and its ledger in a
 * `ResumeNote`, with the names that its earlier runs loaded with `skill` (plan 8F) and every steer that the goal's
 * earlier rounds took, so that a steer that an interruption cut before the model acted on it still reaches the model as
 * an instruction; its owner's words add the goal's own inputs (answers, steering and "continue"), and every round gets the
 * goal's own allowance as its record holds it (its request's and its steering's verbs), because a new run starts a new
 * `TaskSafety`; it is no earlier command's carry, which `TaskAllowance.CARRIES` filters (plan 8H, review I2 of Task 2).
 * The block never holds the goal's own record. A steering message that resumes the goal reaches the run through its
 * inbox instead. The block is quoted with the round's [Quoting], the one that its run quotes its own data with (design
 * D13 of sub-project 6), and the request carries the untrusted texts that the block holds, for the evaluation's record
 * (spec 16.5). Every round carries the
 * command's own words ([commandWords]; plan 8H, "Changes to the design" 14).
 */
object GoalRequests {
    fun request(plan: RoundPlan, taskId: String, knownNames: Set<String>, budget: Int, quoting: Quoting, limits: GoalLimits = plan.limits, closes: Boolean = false): TaskRequest {
        val note = plan.continuedAtWall?.let { ConversationTexts.continuedNote(it, plan.zone, plan.testMode) }
        val quoted = QuotedTexts()
        val block = ContextBlock.build(plan.earlier, budget, plan.zone, quoting.collecting(quoted), note)
        val blockQuoted = block?.let { quoted.sent(it.text) }.orEmpty()
        val words = ownerWords(plan.earlier)
        val carried = categories(plan.earlier.flatMap { it.allowance })
        val resume = plan.resume
            ?: return TaskRequest(
                id = taskId,
                text = plan.text,
                knownNames = knownNames,
                conversation = block?.redacted,
                recordedSteps = block?.steps.orEmpty(),
                command = plan.record.number,
                ownerHistory = words,
                carried = carried,
                goalAllowance = categories(plan.record.allowance),
                limits = limits,
                conversationQuoted = blockQuoted,
                skill = plan.record.skill,
                commandWords = commandWords(plan.record),
                closes = closes,
            )
        return TaskRequest(
            id = taskId,
            text = plan.record.request,
            knownNames = knownNames,
            conversation = block?.redacted,
            recordedSteps = block?.steps.orEmpty(),
            command = plan.record.number,
            ownerHistory = words + goalInputs(plan.record),
            carried = carried,
            goalAllowance = categories(plan.record.allowance),
            checklist = plan.record.checklist,
            resume = ResumeNote(resume, plan.record.ledger, steered(plan.record, plan.waiting), plan.record.loaded, plan.waitsUntil),
            limits = limits,
            conversationQuoted = blockQuoted,
            skill = plan.record.skill,
            commandWords = commandWords(plan.record),
            closes = closes,
        )
    }

    /** The owner's words of [records]: each request, and its answers and steering, also steering that came too late (D8). */
    fun ownerWords(records: List<CommandRecord>): List<String> = records.flatMap { record ->
        listOf(record.request) + record.lines.filter { it.kind in WORDS }.map { it.text }
    }

    /** The owner's words of the command of [record]: its request, and his answers and steering in every round of its goal. */
    fun commandWords(record: CommandRecord): List<String> = ownerWords(listOf(record))

    /** The goal's steering that its earlier rounds took, oldest first: its record's steering but the last [waiting]. */
    fun steered(record: CommandRecord, waiting: Int): List<Steer> =
        record.lines.filter { it.kind == LineKind.OWNER_STEERED }.dropLast(waiting).map { line ->
            Steer(line.text, requireNotNull(line.channel) { "A steering line names its channel" }.toSteer())
        }

    /** A goal's own inputs after its first command: its answers, its steering and its "continue" inputs. */
    fun goalInputs(record: CommandRecord): List<String> = record.lines.filter { it.kind.owners }.map { it.text }

    /** The categories that a record's allowance names by their wire names (D16). */
    fun categories(wires: Collection<String>): Set<Category> = wires.mapNotNullTo(mutableSetOf()) { wire -> Category.entries.firstOrNull { it.wire == wire } }

    // The kinds of an earlier record's lines that hold the owner's words for later commands; "continue" is no words of his.
    private val WORDS = setOf(LineKind.OWNER_ANSWERED, LineKind.OWNER_STEERED, LineKind.OWNER_TOO_LATE)
}
