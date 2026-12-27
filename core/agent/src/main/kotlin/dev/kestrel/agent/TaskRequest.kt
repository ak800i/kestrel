package dev.kestrel.agent

import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.loop.Redacted
import dev.kestrel.safety.Category

/**
 * One task run as the owner gave it (design D1 and D3 of sub-project 5; design 5.4 of sub-project 7). [id] is
 * `task-<n>-<8 hex characters>`, which `:app` makes and which also names the task in the activity log and the network log
 * (D25). [text] is the owner's command in his own words; when [resume] is set, it is the goal's first command in its
 * record's form, which was redacted once already and is never redacted again (design 7.6). [knownNames] are the contact
 * names that `:app` read on the phone when Kestrel has the contacts permission, for the task's allowance (D13); no screen
 * text is among them.
 *
 * Within a conversation (sub-project 7): [conversation] is the records block of its earlier commands, which goes into the
 * context after the test-mode note (design 8.4), and [conversationQuoted] are the untrusted texts that the block quotes,
 * without marks, which the evaluation's record reads as texts that the model read (spec 16.5); [ownerHistory] are the
 * owner's words of its earlier commands, answers and steering, which count as his own text (D8); [carried] is the
 * allowance of its earlier commands, of which only the categories of `TaskAllowance.CARRIES` count (D16); [goalAllowance]
 * is the allowance that this command's own words gave in its goal's earlier rounds (its request and his steering, as its
 * record holds it), which counts whole, because no earlier command's (plan 8H, review I2 of Task 2); [checklist] and
 * [resume] are set when a goal resumes in a new run (design 7.6); and [limits] are one round's limits (D7). [skill] names
 * the skill that the owner started the command with by its `/` (spec 22.6.3; plan 8F), which every run of the command
 * holds in its context when the pin holds it and he may start it. [commandWords] are the owner's words of this command
 * (spec 22.8.1; plan 8H, "Changes to the design" 14): its request and his answers and steering in every round of its goal,
 * never an earlier command's; a request that names none has only [text]. [recordedSteps] are the data notes that
 * [conversation] shows in full, which `finish` may cite as evidence by their command and step, and [command] is this
 * command's own number in its conversation, by which such evidence names this task's own step (plan 9A). toString prints
 * only lengths and counts (D25).
 */
data class TaskRequest(
    val id: String,
    val text: String,
    val knownNames: Set<String> = emptySet(),
    val conversation: Redacted? = null,
    val ownerHistory: List<String> = emptyList(),
    val carried: Set<Category> = emptySet(),
    val checklist: Checklist? = null,
    val resume: ResumeNote? = null,
    val limits: GoalLimits = GoalLimits(),
    val conversationQuoted: List<String> = emptyList(),
    val skill: String? = null,
    val commandWords: List<String> = listOf(text),
    val goalAllowance: Set<Category> = emptySet(),
    val recordedSteps: Set<RecordedStep> = emptySet(),
    val command: Int? = null,
    /**
     * Whether the round, once its steps are used up, gets one more reply that may only `finish` or `fail` (spec 11.7), which
     * the kind of its session decides (`CustomizationContext.closesRounds`).
     */
    val closes: Boolean = false,
) {
    override fun toString(): String =
        "TaskRequest(idLength=${id.length}, textLength=${text.length}, knownNames=${knownNames.size}, " +
            "conversation=${conversation?.text?.length}, ownerHistory=${ownerHistory.size}, carried=${carried.sorted()}, goalAllowance=${goalAllowance.sorted()}, " +
            "checklist=$checklist, resume=$resume, limits=$limits, conversationQuoted=${conversationQuoted.size}, skill=${skill?.length}, " +
            "commandWords=${commandWords.size}, recordedSteps=${recordedSteps.size}, command=$command, closes=$closes)"

    companion object {
        /** The first line of every [conversation] block, which the system prompt names (design 8.4 of sub-project 7). */
        const val CONVERSATION_HEADER = "This conversation so far:"
    }
}

/**
 * A data note of an earlier command that the records block shows in full (plan 9A): the [command]'s number and the [step]
 * of the data tool that read it, as "Data from list_sms at step 1" below "Command 1" names it. A routine's step is none.
 */
data class RecordedStep(val command: Int, val step: Int)
