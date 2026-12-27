package dev.kestrel.agent.loop

import dev.kestrel.agent.MemoryCounts
import dev.kestrel.agent.loop.HistoryBudget.Stage
import dev.kestrel.agent.observe.Observation
import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.chat.ToolSpec
import dev.kestrel.providers.http.RequestMeta
import dev.kestrel.providers.profiles.ModelRole

/** A tool call's result text, before the step's observation or data lines are added to it (design D3 and D6). */
data class ResultText(val callId: String, val name: String, val text: Redacted, val failed: Boolean = false) {
    override fun toString(): String = "ResultText(nameLength=${name.length}, text=$text, failed=$failed)"
}

/**
 * One step as it enters the conversation (design D3): the model's [reply] exactly as it came, one [results] entry for each
 * of its tool calls, and what the executed call [observedCall] brought: a new [observation] or a data tool's [data] lines,
 * which go below its result line and shrink to [summary] later. A [screenshot] follows as a user message, because tool
 * results carry text only; a [reprompt] follows as a user message when the reply had no call that Kestrel could use.
 * The owner's instructions that arrived after the step ([guidance]; spec 22.5.3, plan 8C) go below the result line of its
 * first call, the one that ran, above what it brought; they never shrink, so the model has them while the step is in the
 * request ([Conversation.holdsStep]). [stepsLeft] is the round's budget after the step (spec 11.2), the last line of its
 * first result or of its reprompt, which never changes, so that the messages only grow.
 */
class Step(
    val number: Int,
    val reply: ChatMessage.Assistant,
    val results: List<ResultText>,
    val observedCall: String? = null,
    val observation: Observation? = null,
    val data: Redacted? = null,
    val summary: Redacted? = null,
    val screenshot: Part.Image? = null,
    val reprompt: Redacted? = null,
    val guidance: Redacted? = null,
    val stepsLeft: Redacted? = null,
) {
    init {
        val calls = reply.toolCalls.map { it.id }
        require(results.map { it.callId } == calls) { "A step needs one result for each tool call, in order" }
        require(guidance == null || results.isNotEmpty()) { "A step's guidance goes below the result of its first call" }
        require(observation == null || data == null) { "A step brings an observation or data lines, not both" }
        if (observation != null || data != null) {
            require(observedCall != null && observedCall in calls) { "The observed call must be one of the step's calls" }
            require(summary != null) { "A step with an observation or data lines needs its one-line summary" }
        }
    }

    override fun toString(): String =
        "Step(number=$number, calls=${results.size}, observation=${observation != null}, data=${data != null}, " +
            "screenshot=${screenshot != null}, reprompt=${reprompt != null}, guidance=${guidance != null})"
}

/**
 * The conversation of one task (design D3 and D5; spec 11.2 and D54). Every request has the same [system] prompt and the
 * same [tools]; the per-task [context] goes into `ChatRequest.context`. The messages are the [task] message, the first
 * observation in a user message of its own, and then the steps.
 *
 * The working memory (plan 9A, decision 1): every step stays in full while the request fits the [HistoryBudget] of the
 * model that gets it, which the loop passes to each [request], so that a switch of models changes it (D7). Before the
 * budget is reached, two changes only are made to a written message: when an observation stops being the newest, it is
 * relabelled once as an earlier screen whose numbers are no longer valid, and a screenshot is a line from the next step on.
 * So between two compactions the messages only grow, and `cacheAfter` names the last message before the newest
 * observation's step. When a request would pass the budget, it is compacted once, in stages, oldest first within each, down
 * to the stage's low-water mark: the earlier screens shrink to their summaries; then the facts (a data tool's lines and a
 * `look_closer` step's observation); then the oldest steps are left out whole, with one line that counts them. The newest
 * observation, the step before it and the newest two steps never shrink and are never left out; a result line, a reprompt
 * and the text that `skill` loaded have no shrunk form and go only with their whole step. A shrunk step never grows back.
 *
 * Kestrel keeps every assistant message as it came, with its reasoning state, except that for a model with Claude's
 * signed thinking ([signedThinking]) a compaction removes the reasoning of the assistant messages up to the
 * last step that it changed (D32 item 9), and [growOnly] undoes the rewrites that no accepted request carried and stops
 * every later one; when the provider refuses the thinking itself, [forgetThinking] takes it out for the rest of the run. An owner's message while the goal acts (design 7.3 of sub-project 7), Kestrel's message with the
 * owner's instructions that arrived after his steering or with the screen after a pause (spec 22.5.3; plan 8C), and
 * Kestrel's message at a switch of models for steps without progress (spec 11.7; plan 9A), are user messages after the
 * last step, which never change, never shrink and are never left out, so they only append to what the caches hold. The
 * conversation counts what its working memory did ([memory]). Every text in here is [Redacted] or an [Observation], which
 * the observation builder redacted, so nothing is redacted twice (D17).
 */
class Conversation(
    private val system: String,
    private val tools: List<ToolSpec>,
    private val context: Redacted?,
    private val task: Redacted,
    first: Observation,
    private val taskId: String,
    private val signedThinking: Boolean = false,
    private val cacheKey: String? = CACHE_KEY,
) {
    private val taskMessage = user(task.text)

    /** The tokens of the fixed part, the tools, the system prompt, the context and the task message, by [RequestTokens]. */
    val fixedTokens: Int = RequestTokens.of(
        ChatRequest(system = system, messages = listOf(taskMessage), tools = tools, maxOutputTokens = MAX_OUTPUT_TOKENS, context = context?.text),
    )

    /** The budget of the compaction that the newest request needed, or null when it needed none (plan 9A, Task 6 reports it). */
    var compactedAt: Int? = null
        private set

    // What a compaction may do to an entry: a screen shrinks first, a fact last, a step only goes whole, a message stays.
    private enum class Kind { SCREEN, FACT, STEP, MESSAGE }

    private enum class State {
        FULL,
        EARLIER,
        SHRUNK,
        LEFT_OUT,
        ;

        // Whether a compaction took what the entry brought out of the requests: shrunk to its summary, or left out whole.
        val shortened: Boolean get() = this == SHRUNK || this == LEFT_OUT
    }

    private class Entry(
        val number: Int,
        var original: ChatMessage.Assistant?,
        val results: List<ResultText>,
        val observedCall: String?,
        val note: Redacted?,
        val observation: Observation?,
        val data: Redacted?,
        val summary: Redacted?,
        val screenshot: Part.Image?,
        val reprompt: Redacted?,
        val guidance: Redacted?,
        val kind: Kind,
        val stepsLeft: Redacted? = null,
    ) {
        var reply = original
        var state = State.FULL

        // Whether a request after its step's own carried the screenshot; from then on it is a line (spec 11.6).
        var imageSent = false
    }

    private class Saved(val entry: Entry, val state: State, val reply: ChatMessage.Assistant?, val imageSent: Boolean)

    private val entries = mutableListOf(
        Entry(0, null, emptyList(), null, null, first, null, Redacted.kestrel(first.firstScreen()), null, null, null, Kind.SCREEN),
    )
    private var growing = false

    /** Whether the provider refused the signed thinking, which the run then sends no more ([forgetThinking]). */
    var forgotThinking = false
        private set

    // The entries as they were before the first rewrite that no provider has accepted yet: a new step's reply shows that
    // the request built before it was accepted, so its rewrites are known good.
    private var unconfirmed: List<Saved>? = null

    /** The newest observation, whose numbers the model may use. */
    val newestObservation: Observation get() = entries.last { it.observation != null }.observation!!

    // The working memory's counts (plan 9A, Task 7): the compactions, the shortened facts that a data step read again, and
    // the steps that brought a shortened observation's content again.
    private var compactions = 0
    private val reread = mutableSetOf<Entry>()
    private var reopened = 0

    /**
     * What the working memory did so far (plan 9A, Task 7), counts only, for the run's report: the requests that a
     * compaction changed; the facts that are shrunk or left out, which are the facts that a compaction's second stage
     * shrank, since its third leaves out only steps whose facts it shrank; how many of those a later data step read again
     * by the same tool with the same arguments; and the steps whose observation has the fingerprint of an observation that
     * is shrunk or left out. A screen after a pause counts as no step, and a fact that [growOnly]'s undo gave back in full
     * no longer counts as shrunk.
     */
    val memory: MemoryCounts
        get() = MemoryCounts(
            compactions = compactions,
            factsShrunk = entries.count { it.kind == Kind.FACT && it.state.shortened },
            factsReread = reread.size,
            screensReopenedAfterShrink = reopened,
        )

    /** Whether the conversation only grows from now on (D32 item 9's fallback). */
    val growsOnly: Boolean get() = growing

    /**
     * The steps whose observation or data lines the next request carries as their one-line summary, in their order (0 is
     * the run's first observation); the transcript's `RequestSent` names them (spec 22.2.1; plan 8A).
     */
    val shrunkSteps: List<Int> get() = entries.filter { it.state == State.SHRUNK }.map { it.number }.distinct()

    /**
     * The earlier steps that the requests leave out, which a compaction's last stage left out whole, each once and in their
     * order (spec 11.2); the transcript's `RequestSent` counts them.
     */
    val leftOutSteps: List<Int> get() = entries.filter { it.state == State.LEFT_OUT }.map { it.number }.distinct()

    fun add(step: Step) {
        unconfirmed = null
        remember(step)
        val kind = when {
            step.data != null -> Kind.FACT
            step.observation == null -> Kind.STEP
            step.results.first { it.callId == step.observedCall }.name == Tools.LOOK_CLOSER -> Kind.FACT
            else -> Kind.SCREEN
        }
        entries += Entry(
            step.number, if (forgotThinking) withoutSignedThinking(step.reply) else step.reply, step.results, step.observedCall, null, step.observation, step.data, step.summary,
            step.screenshot, step.reprompt, step.guidance, kind, step.stepsLeft,
        )
        if (growing) return
        // A screenshot goes with its step only: from the next step on, the observation keeps what the model needs from it.
        val sent = entries.dropLast(1).filter { it.screenshot != null && !it.imageSent }
        if (sent.isNotEmpty()) {
            rewriting()
            sent.forEach { it.imageSent = true }
        }
        if (step.observation != null) settle()
    }

    /** A new observation without a reply, after the task was paused and resumed (design D2), in a user message. */
    fun addObservation(number: Int, note: Redacted, observation: Observation) {
        val summary = Redacted.kestrel(observation.firstScreen().replaceFirst(FIRST_SCREEN, AFTER_PAUSE))
        entries += Entry(number, null, emptyList(), null, note, observation, null, summary, null, null, null, Kind.SCREEN)
        if (!growing) settle()
    }

    /**
     * The owner's [message] while the goal acts, after step [number] (design 7.3 of sub-project 7), in a user message of
     * its own. It never shrinks and a compaction never leaves it out.
     */
    fun addOwnerMessage(number: Int, message: Redacted) = addMessage(number, message)

    /**
     * Kestrel's [message] of the owner's instructions after step [number], which arrived after the owner's steering or with
     * the screen after a pause (spec 22.5.3; plan 8C), in a user message of its own. As an owner's message, it never
     * shrinks and a compaction never leaves it out, so the model has the instructions for the rest of the run.
     */
    fun addGuidance(number: Int, message: Redacted) = addMessage(number, message)

    /**
     * Kestrel's own [message] after step [number] (spec 11.7; plan 9A, Task 7): why a more capable model goes on after
     * steps without progress, in a user message of its own. As an owner's message, it never shrinks and a compaction never
     * leaves it out, so every later request holds it unchanged in its place.
     */
    fun addKestrelMessage(number: Int, message: Redacted) = addMessage(number, message)

    /**
     * Whether the requests still hold the reply and results of step [number] (spec 22.6.2; plan 8C): false once a
     * compaction left it out. A text in its results that never shrinks, such as a text that `skill` loaded or the owner's
     * instructions that arrived after it, is in the request while its step is held.
     */
    fun holdsStep(number: Int): Boolean = entries.any { it.number == number && it.original != null && it.state != State.LEFT_OUT }

    // What a new step tells the working memory's counts: a data step that reads a shortened fact again by the same tool with
    // the same arguments, and a step that brings a shortened observation's content again.
    private fun remember(step: Step) {
        val shortened = entries.filter { it.state.shortened }
        if (step.data != null) {
            val call = step.reply.toolCalls.first { it.id == step.observedCall }
            reread += shortened.filter { it.kind == Kind.FACT && it.data != null && it.observedToolCall()?.sameCall(call) == true }
        }
        val fingerprint = step.observation?.fingerprint ?: return
        if (shortened.any { it.observation?.fingerprint == fingerprint }) reopened++
    }

    private fun Entry.observedToolCall(): AssistantPart.ToolCall? = original?.toolCalls?.firstOrNull { it.id == observedCall }

    private fun AssistantPart.ToolCall.sameCall(other: AssistantPart.ToolCall): Boolean = name == other.name && arguments == other.arguments

    // A user message after step [number] that never shrinks and is never left out.
    private fun addMessage(number: Int, message: Redacted) {
        entries += Entry(number, null, emptyList(), null, message, null, null, null, null, null, null, Kind.MESSAGE)
    }

    /**
     * Nothing is rewritten from now on, because a provider refused the history after a rewrite (D32 item 9): the
     * compactions, removed reasoning, relabelled observations and screenshot lines that no accepted request has carried
     * yet are undone, so that the retry is the last accepted request with the new steps appended, and from then on nothing
     * shrinks, loses its reasoning or is relabelled, since newer Claude models also refuse signed thinking after a change
     * of an earlier tool result. `ToolArguments` still checks every number against the newest observation.
     */
    fun growOnly() {
        unconfirmed?.let { saved ->
            val before = saved.associateBy { it.entry }
            for (entry in entries) {
                val was = before[entry]
                entry.state = was?.state ?: State.FULL
                entry.reply = was?.reply ?: entry.original
                entry.imageSent = was?.imageSent ?: false
            }
        }
        growing = true
        unconfirmed = null
    }

    /**
     * Takes Claude's signed thinking out of the history and of every later reply, because a provider refused the history
     * that only grew too ([growOnly]); without it nothing signs the history, so it may be rewritten again. False when the
     * history holds none, so that the refusal has another cause.
     */
    fun forgetThinking(): Boolean {
        if (entries.none { entry -> entry.reply?.let { withoutSignedThinking(it) != it } == true }) return false
        for (entry in entries) {
            entry.original = entry.original?.let(::withoutSignedThinking)
            entry.reply = entry.original
        }
        forgotThinking = true
        growing = false
        unconfirmed = null
        return true
    }

    /**
     * The request for model reply number [step] (1 for the task's first) within [budget], compacted when it would pass it;
     * or null when nothing more can go: when even the fixed part, the protected steps and the messages pass the budget, or,
     * once the conversation only grows, when the request passes the window less the reply (spec 11.2).
     */
    fun request(toolChoice: ToolChoice, reasoning: ReasoningLevel?, step: Int, budget: HistoryBudget): ChatRequest? {
        val compaction = if (growing) Compaction.NONE else compact(budget)
        compactedAt = budget.tokens.takeIf { compaction == Compaction.DONE }
        if (compaction == Compaction.DONE) compactions++
        if (compaction == Compaction.TOO_LARGE) return null
        val (messages, cacheAfter) = messages()
        val request = ChatRequest(
            system = system,
            messages = messages,
            tools = tools,
            toolChoice = toolChoice,
            reasoning = reasoning,
            maxOutputTokens = MAX_OUTPUT_TOKENS,
            cacheKey = cacheKey,
            meta = RequestMeta(taskId = taskId, agentStep = step > 1),
            context = context?.text,
            cacheAfter = cacheAfter,
        )
        val ceiling = budget.ceiling
        return if (growing && ceiling != null && RequestTokens.of(request) > ceiling) null else request
    }

    // Before a rewrite: the entries as the last accepted request had them, unless they are recorded already.
    private fun rewriting() {
        if (unconfirmed == null) unconfirmed = entries.map { Saved(it, it.state, it.reply, it.imageSent) }
    }

    // After a new observation: every earlier observation that is still in full is relabelled, once.
    private fun settle() {
        val earlier = entries.dropLast(1).filter { it.observation != null && it.state == State.FULL }
        if (earlier.isEmpty()) return
        rewriting()
        earlier.forEach { it.state = State.EARLIER }
    }

    // What a request's compaction did: nothing, since the request fits; compacted it to fit; or found that nothing more can go.
    private enum class Compaction { NONE, DONE, TOO_LARGE }

    // Compacts the history when the request would pass [budget].
    private fun compact(budget: HistoryBudget): Compaction {
        var total = tokens()
        if (total <= budget.tokens) return Compaction.NONE
        val kept = protectedSteps()
        var last = -1
        fun change(index: Int, state: State) {
            rewriting()
            val entry = entries[index]
            total -= tokensOf(entry) + leftOutTokens()
            entry.state = state
            total += tokensOf(entry) + leftOutTokens()
            last = maxOf(last, index)
        }
        fun shrink(kind: Kind, mark: Int) {
            for ((index, entry) in entries.withIndex()) {
                if (total <= mark) return
                if (entry.kind == kind && entry.number !in kept && !entry.state.shortened) change(index, State.SHRUNK)
            }
        }
        shrink(Kind.SCREEN, budget.lowWater(Stage.SCREENS))
        if (total > budget.lowWater(Stage.SCREENS)) shrink(Kind.FACT, budget.lowWater(Stage.FACTS))
        if (total > budget.lowWater(Stage.FACTS)) {
            // The first observation stays as the run's start; the oldest steps after it go whole: a step's entries together,
            // with the screen after a pause that came with it, and no protected step. Messages stay.
            val steps = (1 until entries.size)
                .filter { entries[it].kind != Kind.MESSAGE && entries[it].state != State.LEFT_OUT && entries[it].number !in kept }
                .groupBy { entries[it].number }
            for (step in steps.values) {
                if (total <= budget.lowWater(Stage.STEPS)) break
                step.forEach { change(it, State.LEFT_OUT) }
            }
        }
        if (signedThinking) for (index in 0..last) entries[index].reply = entries[index].reply?.let(::withoutSignedThinking)
        return if (tokens() <= budget.tokens) Compaction.DONE else Compaction.TOO_LARGE
    }

    // The steps whose entries never shrink and are never left out, by their numbers, since the screen after a pause shares
    // its step's number: the newest observation's step, the step before it and the newest two steps. Owner messages and
    // guidance messages are never touched by their kind.
    private fun protectedSteps(): Set<Int> {
        val steps = entries.filter { it.kind != Kind.MESSAGE }.map { it.number }.distinct()
        val newest = entries.last { it.observation != null }.number
        return setOfNotNull(newest, steps.lastOrNull { it < newest }) + steps.takeLast(2)
    }

    // The request's tokens as RequestTokens counts them: the fixed part, each entry's messages and the left-out line.
    private fun tokens(): Int = fixedTokens + entries.sumOf(::tokensOf) + leftOutTokens()

    private fun tokensOf(entry: Entry): Int = messagesOf(entry).sumOf(RequestTokens::of)

    private fun leftOutTokens(): Int = leftOutLine()?.let(RequestTokens::of) ?: 0

    private fun leftOutLine(): ChatMessage? = leftOutSteps.size.takeIf { it > 0 }?.let { user("($it earlier steps left out.)") }

    private fun messages(): Pair<List<ChatMessage>, Int> {
        val messages = mutableListOf<ChatMessage>(taskMessage)
        val newest = entries.indexOfLast { it.observation != null }
        var cacheAfter = 0
        for ((index, entry) in entries.withIndex()) {
            if (index == newest) cacheAfter = messages.size - 1
            messages += messagesOf(entry)
            if (index == 0) leftOutLine()?.let { messages += it }
        }
        return messages to cacheAfter
    }

    private fun messagesOf(entry: Entry): List<ChatMessage> {
        if (entry.state == State.LEFT_OUT) return emptyList()
        val messages = mutableListOf<ChatMessage>()
        val reply = entry.reply
        if (reply == null) {
            val observation = entry.observation
            val body = when {
                // An owner's message (design 7.3 of sub-project 7), or Kestrel's message with the owner's instructions (plan 8C).
                observation == null -> entry.note!!.text
                entry.state == State.SHRUNK -> entry.summary!!.text
                entry.state == State.EARLIER -> listOfNotNull(entry.note?.text, observation.earlier()).joinToString("\n")
                else -> listOfNotNull(entry.note?.text, observation.text).joinToString("\n")
            }
            messages += user(body)
        } else {
            messages += reply
            for ((index, result) in entry.results.withIndex()) {
                val guidance = entry.guidance?.takeIf { index == 0 }?.text
                val brought = if (result.callId == entry.observedCall) brought(entry) else null
                val left = entry.stepsLeft?.takeIf { index == 0 }?.text
                messages += ChatMessage.ToolResult(result.callId, result.name, listOfNotNull(result.text.text, guidance, brought, left).joinToString("\n"), result.failed)
            }
        }
        entry.screenshot?.let { image ->
            messages += if (entry.imageSent) user("(The screenshot of step ${entry.number} was here.)") else ChatMessage.User(listOf(image))
        }
        entry.reprompt?.let { messages += user(listOfNotNull(it.text, entry.stepsLeft?.takeIf { entry.results.isEmpty() }?.text).joinToString("\n")) }
        return messages
    }

    // What the observed call brought, below its result line and the step's guidance, which never shrink: the observation,
    // relabelled once it is no longer the newest, or the data lines; shrunk, the step's summary.
    private fun brought(entry: Entry): String = when {
        entry.state == State.SHRUNK -> entry.summary!!.text
        entry.observation != null && entry.state == State.EARLIER -> entry.observation.earlier()
        entry.observation != null -> entry.observation.text
        else -> entry.data!!.text
    }

    private fun user(text: String) = ChatMessage.User(listOf(Part.Text(text)))

    override fun toString(): String = "Conversation(steps=${entries.size - 1}, leftOut=${leftOutSteps.size}, growsOnly=$growing)"

    companion object {
        /**
         * The output limit of every request of a run to its models, the steps', the completion audit's and the vision
         * parse's, for both roles: the limit includes reasoning on most styles, so a smaller one leaves a reasoning model no
         * room for its answer, and unused tokens cost nothing (D3).
         */
        const val MAX_OUTPUT_TOKENS = 4_096

        /** `prompt_cache_key` for OpenAI's own API: one key for every task, so that tasks share the cached prefix (D5). */
        const val CACHE_KEY = "kestrel-agent"
        private const val FIRST_SCREEN = "First screen"
        private const val AFTER_PAUSE = "Screen after the pause"

        /** Claude's signed thinking comes back in these styles only (Anthropic's wire, also on Vertex and Foundry, and Bedrock). */
        private val SIGNED_STYLES = setOf(RequestStyle.ANTHROPIC, RequestStyle.BEDROCK)

        private fun withoutSignedThinking(reply: ChatMessage.Assistant): ChatMessage.Assistant =
            ChatMessage.Assistant(reply.parts.filterNot { it is AssistantPart.Reasoning && it.state.style in SIGNED_STYLES })

        /** The reasoning level of a request to [role]'s model: low for the versatile model, none for the lightweight one (D3). */
        fun reasoning(role: ModelRole): ReasoningLevel? = if (role == ModelRole.VERSATILE) ReasoningLevel.LOW else null
    }
}
