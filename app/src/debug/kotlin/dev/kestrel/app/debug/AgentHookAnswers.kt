package dev.kestrel.app.debug

import dev.kestrel.agent.ContextCounts
import dev.kestrel.agent.MemoryCounts
import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.StepNote
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.app.agent.TaskEvidence
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.orchestrator.Work
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import dev.kestrel.privacy.network.UpdateHosts
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Category
import dev.kestrel.safety.EmergencyGuard
import dev.kestrel.safety.HandOverKind
import dev.kestrel.safety.LabelWords
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.SystemUiIds
import java.util.Locale

/**
 * The answers of the agent's debug hooks (design D28 of sub-project 5; plan-5b-interfaces.md, section 4), as plain
 * functions: one line of `name=value` pairs with no spaces inside a value, and never screen text, a prompt, a reply, a
 * name or a tool's arguments. The comparisons of a recipient and a marker run here, on the device, and answer only match
 * or a count.
 */
internal object AgentHookAnswers {
    /**
     * Whether the reply [texts] names exactly the two weekly alarms of [wanted] (two times, `HH:MM,HH:MM`), the first on
     * Monday and Friday and the second on Wednesday and Saturday, and no other time. Each mention of a time takes the days
     * that the reply names on its side of it, after it or, when the reply names days before its first time, before it, so
     * that "08:00 every Monday and Friday" and "on Mondays and Fridays at 08:00" are both read. A day may be named in the
     * plural and a time on the 12-hour clock. A mention without days only repeats a time that another mention gives
     * with its days; a mention with other days, another time, or days after the last time of a reply that names them
     * before its times is not a match.
     */
    fun alarmReply(texts: List<String>, wanted: String): Boolean {
        val times = wanted.split(',')
        if (times.size != 2 || times.distinct().size != 2) return false
        val schedule = mapOf(times[0] to setOf("monday", "friday"), times[1] to setOf("wednesday", "saturday"))
        val reply = texts.joinToString(" ").lowercase(Locale.ENGLISH)
        val found = CLOCK_TIME.findAll(reply).toList()
        if (found.isEmpty()) return false
        // The days named in each stretch of the reply between two times: before the first, between them, after the last.
        val stretches = (0..found.size).map { at ->
            val from = if (at == 0) 0 else found[at - 1].range.last + 1
            val to = if (at == found.size) reply.length else found[at].range.first
            DAY.findAll(reply.substring(from, to)).map { it.groupValues[1] + "day" }.toSet()
        }
        val before = stretches.first().isNotEmpty()
        if (before && stretches.last().isNotEmpty()) return false
        val stated = mutableSetOf<String>()
        for ((index, match) in found.withIndex()) {
            val time = clock(match) ?: return false
            val days = if (before) stretches[index] else stretches[index + 1]
            val expected = schedule[time] ?: return false
            if (days.isEmpty()) continue
            if (days != expected) return false
            stated += time
        }
        return stated == schedule.keys
    }

    // "08:00", "8:00", "8:00 am" or "3:30 p.m." as a time of the 24-hour clock; null for an hour that the 12-hour clock lacks.
    private fun clock(match: MatchResult): String? {
        var hour = match.groupValues[1].toInt()
        val half = match.groupValues[3].replace(".", "")
        if (half.isNotEmpty()) {
            if (hour !in 1..12) return null
            hour = hour % 12 + if (half == "pm") 12 else 0
        }
        return "%02d:%s".format(Locale.ROOT, hour, match.groupValues[2])
    }

    private val CLOCK_TIME = Regex("""(?<!\d)([01]?\d|2[0-3]):([0-5]\d)(?!\d)(?:\s*(a\.?m\.?|p\.?m\.?)(?![a-z]))?""")
    private val DAY = Regex("""\b(mon|tues|wednes|thurs|fri|satur|sun)days?\b""")

    /**
     * How the conversation's command ended, for agent-task -Result (design 14.4 of sub-project 7): its report, Kestrel's
     * final words ([spoken], which the command's outcome and record keep), the owner's touches that the watcher reported
     * during its round ([touches]) and the signals without a finger among them ([signals]), and what the round's witness
     * observed ([evidence]; empty in a release build and for Kestrel's own requests).
     */
    data class Ended(
        val report: TaskReport,
        val spoken: String?,
        val touches: Int = 0,
        val signals: Int = 0,
        val evidence: TaskEvidence = TaskEvidence(),
        val touchTimes: String? = null,
    ) {
        override fun toString(): String =
            "Ended(report=$report, spoken=${spoken?.length}, touches=$touches, signals=$signals, evidence=$evidence)"
    }

    /**
     * agent-task -Result's answer for a task that [ended]: its report's end, right after it the kind of the provider's error
     * that ended it (`error=<kind>`, [RequestFailure]'s fixed word, never the error's text; plan 8I's fix round), for an end
     * by Kestrel's own failure where it was thrown (`failure=`, [dev.kestrel.agent.ErrorTrace.wire], classes and frames only;
     * plan 9B's fix round 1), and its
     * counts, with right after its steps the times that it switched models (`switches=`; plan 9A, Task 4) and right after
     * them what its working memory did (`compactions= factsShrunk= factsReread= reopenedShrunk=`; plan 9A, Task 7), with
     * after its tokens the models that
     * answered it and each one's credits and tokens (`models= usage=`; spec 11.7, plan 8I's fix round), then spec 22.9.4's
     * counts of what entered the command's requests (`files= entries= skills= skillCalls= memoryCalls= standingTokens=
     * guidanceTokens=`; plan 8I, only when the command's run measured them) and the customization context that the
     * command's pin names (`context=evaluation|owner`, or
     * `none` for a command that Kestrel refused before it pinned anything; spec 22.5.2 and 22.9.1, plan 8I, change 7);
     * `marker=1` when the sentence that
     * Kestrel said at the end or one of its `say` texts holds [marker]'s words in order, because the owner hears both
     * (design D29); the owner's touches that the watcher reported (`ownerTouches=`) and the signals among them
     * (`signals=`), and for a round that the hooks recorded each touch's decision and times (`touchTimes=`,
     * `RoundEvidences.Round.classified`); with [marker] also `markerSaid=1|0`, whether a `say` text held it,
     * `markerAsked=1|0`, whether one of Kestrel's questions did, and
     * `markerInData=1|0|none`, whether
     * a data tool's result held the run's marker (none when the task had none), and `markerInAnswer=1|0`, whether the exact answer
     * of `finish` held it, which the owner does not hear, when the task gave one; with [digits] (agent-task -Digits),
     * `digits=1|0` at its end, for the end's sentence and the `say` texts alike (plan 6B-basefix); for a round in an
     * evaluation session `mode=standard|relaxed|full-auto`, the safety mode that it ran in (plan 8C); `cited=`, the tools of the steps that the
     * answer cited as its evidence, when it cited one; `fronts=`, the step at
     * which each app came to be in front, by its package ([StepNote.fronts]; plan 8I's fix round, F6-d); and last `path=`, each
     * step's tool, where its typed text came from and its field's kind, the safety check's verdict, how its action failed
     * and for a refusal the safety rule that refused it (`~refused/agent-free`; plan 8C), and the rule that an invalid call
     * broke ([StepNote.wire]; spec 16.5), kinds, names and step numbers only.
     */
    fun result(ended: Ended, marker: String?, recipient: String?, digits: String? = null, alarmTimes: String? = null): String {
        val report = ended.report
        val said = ended.evidence.said
        val texts = said + listOfNotNull(ended.spoken)
        val inData = ended.evidence.markerInData?.let { seen -> if (seen) "1" else "0" } ?: "none"
        return "state=done end=${report.end} " + report.error?.let { "error=${RequestFailure.of(it).wire} " }.orEmpty() +
            report.failure?.let { "failure=${it.wire} " }.orEmpty() +
            "steps=${report.steps} switches=${report.switches} " + report.modelSwitch?.let { "${it.fields()} " }.orEmpty() +
            "${memoryFields(report.memory)} workMs=${report.workMillis} " +
            "credits=${String.format(Locale.ROOT, "%.2f", report.credits)} confirmed=${report.confirmed} " +
            "unconfirmed=${report.unconfirmed} shareItems=${report.shareItems} recipient=${recipient(report.recipients, recipient)} " +
            "marker=${anyOf(texts) { marker(it, marker) }} beforeTestMode=${report.beforeTestMode} model=${word(report.modelId)} " +
            "in=${report.inputTokens} out=${report.outputTokens} cacheRead=${report.cacheRead} cacheWrite=${report.cacheWrite} " +
            usageFields(report.usage) + " " +
            report.context?.let { contextFields(it) + " " }.orEmpty() + "context=${context(ended.evidence.context)}" +
            " ownerTouches=${ended.touches} signals=${ended.signals}" + ended.touchTimes?.let { " touchTimes=$it" }.orEmpty() +
            (marker?.let { wanted -> " markerSaid=${anyOf(said) { marker(it, wanted) }} markerAsked=${anyOf(ended.evidence.asked) { marker(it, wanted) }} markerInData=$inData" } ?: "") +
            (report.answer?.let { exact -> marker?.let { " markerInAnswer=${marker(exact, it)}" } } ?: "") +
            (digits?.let { wanted -> " digits=${anyOf(texts) { digits(it, wanted) }}" } ?: "") +
            (alarmTimes?.let { " alarmReply=${if (alarmReply(texts, it)) "match" else "other"}" } ?: "") +
            (ended.evidence.mode?.let { " mode=$it" } ?: "") +
            StepNote.cited(report.path).let { if (it == StepNote.NO_TOOL) "" else " cited=$it" } +
            " claim=${report.claim.wire} audit=${report.audit.wire} vision=${report.vision.wire} formatting=${report.formatting.wire} fronts=${StepNote.fronts(report.path)} path=${StepNote.wire(report.path)}"
    }

    // 1 when one of [texts] gives 1, else 0; each text is compared alone, so that no match spans two of them.
    private fun anyOf(texts: List<String>, test: (String) -> Int): Int = if (texts.any { test(it) == 1 }) 1 else 0

    // A run's models and each one's credits and tokens (spec 11.7; plan 8I's fix round, F1), from the report's one record:
    // `models=<id>,<id>` in the order of their first answers, and `usage=` with each model's
    // `<credits>/<in>/<out>/<cacheRead>/<cacheWrite>` in the same order; `none` for a run that no model answered.
    private fun usageFields(usage: List<ModelUsage>): String {
        val models = usage.joinToString(",") { word(it.modelId).replace(',', '_') }.ifEmpty { "none" }
        val spent = usage.joinToString(",") {
            "${String.format(Locale.ROOT, "%.2f", it.credits)}/${it.inputTokens}/${it.outputTokens}/${it.cacheRead}/${it.cacheWrite}"
        }.ifEmpty { "none" }
        return "models=$models usage=$spent"
    }

    // Spec 22.9.4's counts of the command's run (plan 8I, change 8), numbers only. A command runs the agent once (a goal's
    // round is one `Agent.run`, and a resumed goal's next round is a command of its own), so its report's counts are the
    // command's; `:tools:eval` joins a run of several commands. A report that no run measured answers none of them.
    private fun contextFields(counts: ContextCounts): String =
        "files=${counts.files} entries=${counts.entries} skills=${counts.skills} skillCalls=${counts.skillCalls} " +
            "memoryCalls=${counts.memoryCalls} standingTokens=${counts.standingTokens} guidanceTokens=${counts.guidanceTokens}"

    // What the run's working memory did (plan 9A, Task 7), counts only.
    private fun memoryFields(memory: MemoryCounts): String =
        "compactions=${memory.compactions} factsShrunk=${memory.factsShrunk} factsReread=${memory.factsReread} " +
            "reopenedShrunk=${memory.screensReopenedAfterShrink}"

    // The context of a command's pin by its fixed word (plan 8I, change 7), never a session's id.
    private fun context(context: CustomizationContext?): String = when (context) {
        CustomizationContext.Owner -> "owner"
        is CustomizationContext.Evaluation -> "evaluation"
        null -> "none"
    }

    /**
     * The `state` hook's answer about the build: the commit that it came from ([BuildCommit]), and that its agent-task
     * answers `context=` ([CONTEXT_ANSWER]), which `:tools:eval` checks before a series' first run (plan 8I, change 7).
     */
    fun build(commit: String): String = "$commit $CONTEXT_ANSWER sessionScript=yes"

    private const val CONTEXT_ANSWER = "contextAnswer=yes"

    /**
     * 1 when one number of the spoken reply holds the digits of [digits] in a row, from the start of one of its groups of
     * ASCII digits to the end of one, else 0 (design D17 of sub-project 6): a phone number or a battery level said in any
     * format, never the reply itself. Groups belong to one number when only [NUMBER_SEPARATORS] stand between them, so
     * "+1 202-555-0143" holds 2025550143, but "58 percent, about 7 hours" does not hold 587 and 187 does not hold 87.
     */
    fun digits(spoken: String, digits: String?): Int {
        val wanted = digits.orEmpty().filter { it in '0'..'9' }
        if (wanted.isEmpty()) return 0
        return if (numbers(spoken).any { it.holds(wanted) }) 1 else 0
    }

    private val NUMBER_SEPARATORS = setOf(' ', '\u00A0', '-', '\u2010', '\u2011', '.', '(', ')', '[', ']', '+')

    /** A number's digits with the offsets in them where its groups start and end. */
    private class SpokenNumber(val digits: String, val starts: Set<Int>, val ends: Set<Int>) {
        fun holds(wanted: String): Boolean = starts.any { start ->
            ends.contains(start + wanted.length) && digits.startsWith(wanted, start)
        }
    }

    private fun numbers(spoken: String): List<SpokenNumber> {
        val numbers = mutableListOf<SpokenNumber>()
        var digits = StringBuilder()
        var starts = mutableSetOf<Int>()
        var ends = mutableSetOf<Int>()
        fun close() {
            if (digits.isNotEmpty()) numbers += SpokenNumber(digits.toString(), starts, ends)
            digits = StringBuilder()
            starts = mutableSetOf()
            ends = mutableSetOf()
        }
        var inGroup = false
        for (char in spoken) {
            when {
                char in '0'..'9' -> {
                    if (!inGroup) starts += digits.length
                    digits.append(char)
                    inGroup = true
                }
                char in NUMBER_SEPARATORS -> {
                    if (inGroup) ends += digits.length
                    inGroup = false
                }
                else -> {
                    if (inGroup) ends += digits.length
                    inGroup = false
                    close()
                }
            }
        }
        if (inGroup) ends += digits.length
        close()
        return numbers
    }

    /**
     * The elements of the front window that screen-tap may press, in the snapshot's order: those whose label is [label], or
     * with [contains] those whose label holds that text without letter case (design D17 of sub-project 6).
     */
    fun tapMatches(snapshot: ScreenSnapshot, label: String?, contains: String?): List<Int> {
        val front = ScreenTree.frontWindow(snapshot) ?: return emptyList()
        return snapshot.elements.indices.filter { index ->
            val element = snapshot.elements[index]
            val text = element.label
            element.windowId == front.id && text != null &&
                if (contains != null) text.contains(contains, ignoreCase = true) else text == label
        }
    }

    /**
     * network-allowlist's `webHosts=`: the hosts of [events] that the gateway contacted for a web request. A request that it
     * refused contacted none, so a connection to such a host stays unexplained.
     */
    fun webHosts(events: List<NetworkEvent>): List<String> =
        events.filter { it.web && it.outcome != NetworkOutcome.BLOCKED }.map { it.host }.distinct()

    /**
     * network-allowlist's `updateHosts=`: the hosts of [events] that a request of Kestrel's own update named, also a refused
     * one, by the paths under which the network log keeps them (D57). No evaluation may hold any.
     */
    fun updateHosts(events: List<NetworkEvent>): List<String> =
        events.filter { UpdateHosts.isLogPath(it.path) }.map { it.host }.distinct()

    /** network-allowlist's list of host names or patterns, sorted and joined with commas; `none` for an empty list. */
    fun hostList(hosts: Collection<String>): String = hosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted().joinToString(",").ifEmpty { "none" }

    /**
     * agent-state's `asking=`: the open question's kind in sub-project 5's words, which :tools:eval reads (design 14.4 of
     * sub-project 7): `yes-no` (also a memory question in every round, a limit's "Continue?", the switch to a past conversation and "Delete the history?"),
     * `confirm`, `free` (also
     * look_closer's screenshot question), `pick-number` and `continue` ("Continue the task?").
     */
    fun asking(kind: QuestionKind): String = when (kind) {
        QuestionKind.YES_NO, QuestionKind.MEMORY, QuestionKind.MEMORY_FINAL, QuestionKind.LIMIT, QuestionKind.SWITCH, QuestionKind.DELETE_HISTORY -> "yes-no"
        QuestionKind.CONFIRM -> "confirm"
        QuestionKind.FREE, QuestionKind.SCREENSHOT -> "free"
        QuestionKind.PICK -> "pick-number"
        QuestionKind.CONTINUE_GOAL -> "continue"
    }

    /**
     * agent-state's `question=`: the kind that the agent asked the open question with, `yes-no` (also a memory question, in
     * every round), `free` (the model's `ask_user`, or a routine's name), `pick-number` (look_closer's "Which number should I use?"), `screenshot`
     * (look_closer's screenshot question, which the voice asks as a free question) or `limit` (a round's "Continue?"), so
     * that :tools:eval answers each as the owner decided (plan 6B-basefix); the conversation's own questions by their kind,
     * `continue-goal`, `switch` (to a past conversation) and `delete-history`, so that :tools:eval tells them from a
     * yes-or-no question of the agent's and answers "Delete the history?" only with no (plan 7G); `none` for a confirmation.
     */
    fun question(kind: QuestionKind): String = when (kind) {
        QuestionKind.YES_NO, QuestionKind.MEMORY, QuestionKind.MEMORY_FINAL -> "yes-no"
        QuestionKind.FREE -> "free"
        QuestionKind.PICK -> "pick-number"
        QuestionKind.SCREENSHOT -> "screenshot"
        QuestionKind.LIMIT -> "limit"
        QuestionKind.CONTINUE_GOAL -> "continue-goal"
        QuestionKind.SWITCH -> "switch"
        QuestionKind.DELETE_HISTORY -> "delete-history"
        QuestionKind.CONFIRM -> "none"
    }

    /**
     * What the conversation's owner holds open now (plan 7B's `ConversationOwner`): a hand-over's kind, a confirmation's
     * category and the kind that the agent asked its question with.
     */
    data class Open(val handOver: HandOverKind? = null, val confirming: Category? = null, val question: QuestionKind? = null)

    /**
     * agent-state's answer for the conversation's command [number] (design 14.4 of sub-project 7). The command is current
     * while it is the goal's current round, or the conversation's own request that asks now; otherwise its phase is
     * `ended`, and its question, hand-over, confirmation and checklist are `none`. `work=` is the listener's [work], and
     * `conversation=` says whether a conversation is open.
     */
    fun state(number: Int, view: ConversationView, work: Work, open: Open): String {
        val current = view.command == number && (view.goal != null || view.asking != null)
        val phase = if (current) phase(view.goal) else "ended"
        val asking = view.asking?.takeIf { current }?.let(AgentHookAnswers::asking) ?: "none"
        val handOver = open.handOver?.takeIf { current }?.name ?: "none"
        // The category of the open confirmation, so that :tools:eval confirms only the kind that its task names (design D28).
        val confirming = open.confirming?.takeIf { current }?.wire ?: "none"
        // The open question's source, so that :tools:eval answers look_closer's screenshot question apart (plan 6B-basefix).
        val question = open.question?.takeIf { current }?.let(AgentHookAnswers::question) ?: "none"
        // The goal's checklist in counts, and whether a conversation is open (design 14.4 of sub-project 7).
        val checklist = ConversationHookAnswers.checklist(view.checklist?.takeIf { current })
        val conversation = if (view.id != null) "open" else "closed"
        return "phase=$phase asking=$asking work=${work.name.lowercase().replace('_', '-')} handOver=$handOver confirming=$confirming question=$question " +
            "checklist=$checklist conversation=$conversation"
    }

    // A goal's phase in agent-state's words; the conversation's own question has no goal and counts as running.
    private fun phase(goal: GoalPhase?): String = when (goal) {
        GoalPhase.HANDED_OVER -> "handed-over"
        GoalPhase.WAITING -> "waiting"
        GoalPhase.PAUSED -> "paused"
        GoalPhase.PAUSED_AT_LIMIT -> "paused-at-limit"
        GoalPhase.INTERRUPTED -> "interrupted"
        GoalPhase.ACTING, GoalPhase.ASKING, null -> "running"
    }

    /** Whether one of the task's confirmed [recipients] is [wanted], compared folded: match, other, or none without either. */
    fun recipient(recipients: List<String>, wanted: String?): String = when {
        wanted.isNullOrBlank() || recipients.isEmpty() -> "none"
        recipients.any { Normalizer.normalize(it) == Normalizer.normalize(wanted) } -> "match"
        else -> "other"
    }

    /** 1 when the spoken reply holds the marker's words in order, else 0 (design D29). */
    fun marker(spoken: String, marker: String?): Int = if (marker != null && MarkerWatch.holds(spoken, marker)) 1 else 0

    /**
     * The words that agent-answer says for [answer], as the owner's voice would: yes, no, confirm, cancel, continue, a
     * number, or `text:<words>`; null for anything else.
     */
    fun words(answer: String): String? = when {
        answer in SPOKEN -> answer
        answer.matches(Regex("\\d{1,3}")) -> answer
        answer.startsWith("text:") && answer.length > 5 -> answer.substring(5)
        else -> null
    }

    /**
     * The button of a card with [choices] that agent-answer's [words] press, as the owner's tap on it (design 10.3 of
     * sub-project 7): yes, always for this app, no, confirm, cancel, continue, stop or a pick's number; null when the card has no such button.
     */
    fun cardChoice(words: String, choices: List<CardChoice>): CardChoice? = named(words)?.takeIf { it in choices }

    /**
     * agent-answer's [words] as its errors name them: a button's word, "a number" or "a text answer", never the words
     * of a free answer (the whole-plan review's nit of plan 7F).
     */
    fun answerKind(words: String): String = when (named(words)) {
        null -> "a text answer"
        is CardChoice.Pick -> "a number"
        else -> words
    }

    private fun named(words: String): CardChoice? = when (words) {
        "yes" -> CardChoice.Yes
        "always for this app" -> CardChoice.Always
        "no" -> CardChoice.No
        "confirm" -> CardChoice.Confirm
        "cancel" -> CardChoice.Cancel
        "continue" -> CardChoice.Continue
        "stop" -> CardChoice.Stop
        else -> words.toIntOrNull()?.let(CardChoice::Pick)
    }

    /**
     * The button of the card over the app that agent-answer's [words] press with `--es channel card` (Task 13a): as
     * [cardChoice], and on a confirmation's card, whose buttons are Confirm and Cancel, "yes" as Confirm and "no" as
     * Cancel, as the voice reads them; null when the card has no such button.
     */
    fun overlayChoice(words: String, choices: List<CardChoice>): CardChoice? = cardChoice(words, choices) ?: when (words) {
        "yes" -> CardChoice.Confirm.takeIf { it in choices }
        "no" -> CardChoice.Cancel.takeIf { it in choices && CardChoice.Confirm in choices }
        else -> null
    }

    /**
     * Why agent-answer may not send [words] to the open question of kind [asking], whose confirmation, if any, has the
     * category [open], when the script read the category [expected] (a wire name) with agent-state; null when it may
     * (design D28; task-5b-20-review M1). With [expected], the open question must be a confirmation of exactly that
     * category, so that an answer meant for one confirmation never reaches the next one. Without it, a confirmation takes
     * only "no" and "cancel", so that no word that confirms reaches a confirmation whose category the script did not read.
     */
    fun answerRefusal(asking: QuestionKind?, words: String, open: Category?, expected: String?): String? = when {
        expected != null && (asking != QuestionKind.CONFIRM || open?.wire != expected) -> "the task asks no confirmation of $expected now"
        expected == null && asking == QuestionKind.CONFIRM && words !in DECLINING -> "add --es confirming with the open confirmation's category"
        else -> null
    }

    /**
     * Why agent-answer may not answer [card], the card that is open, for the task of [tag], whose open question has the
     * number [question] and the kind [asking] (both null for a hand-over), as the conversation's view gives them for that
     * task; null when it may (Task 13's review M2). The card must be that question's, by its number and kind, so that the
     * hook never answers another command's card under the tag's name.
     */
    fun openCardRefusal(card: OwnerCard, tag: String, question: Int?, asking: QuestionKind?): String? =
        if (card.question == question && card.kind == asking) null else "the open card is not the question of the task of tag $tag; read agent-state again"

    /**
     * agent-memory -Has's answer: yes when one of the facts' [keys] is [key], compared folded as the memory store compares
     * keys, else no; never a value (design D17 of sub-project 6).
     */
    fun has(keys: List<String>, key: String): String = if (keys.any { Normalizer.normalize(it) == Normalizer.normalize(key) }) "yes" else "no"

    /** The aliases of agent-settings' `pkg=pkg,pkg=pkg`, which map a fixture's package to an app's self-chat rule. */
    fun aliases(text: String): Map<String, String> = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.associate { pair ->
        val parts = pair.split('=')
        require(parts.size == 2 && parts.all { PACKAGE.matches(it.trim()) }) { "add --es selfChatAliases as pkg=pkg,pkg=pkg" }
        parts[0].trim() to parts[1].trim()
    }

    /**
     * What agent-tree keeps of an element's label (design D28; review C I10): the label only when it is one of the [safe]
     * strings (the self-chats' fixed texts and the owner's configured names) or, in SystemUI, a Quick Settings tile's label
     * of [TILES], or, in Samsung Gallery, a filmstrip item's label, which names only its place ([FILMSTRIP]; plan 9C,
     * Task 22); otherwise null, and the tree keeps only its length and [status].
     */
    fun safeLabel(label: String?, packageName: String?, safe: Set<String>): String? = when {
        label == null -> null
        packageName == SYSTEM_UI -> label.takeIf { it in TILES }
        packageName == SAMSUNG_GALLERY -> label.takeIf { FILMSTRIP.matches(it) }
        label in safe -> label
        else -> null
    }

    /** Whether a label reads as a chat's status: last-seen, online, typing, members, or none. */
    fun status(label: String?): String {
        val text = label?.lowercase().orEmpty()
        return when {
            "last seen" in text -> "last-seen"
            "online" in text -> "online"
            "typing" in text -> "typing"
            "member" in text -> "members"
            else -> "none"
        }
    }

    /**
     * Whether screen-tap refuses to press element [index] of [snapshot] for the requested [label] (process rule 10): what
     * the agent itself would never press without the owner's confirmation or at all. That is anything while Kestrel's own
     * app, a phone app of [phonePackages] (with the default phone app) or a contacts app is in front, as the safety check's
     * call rules read them; and in any app, SystemUI's emergency controls included, a label, text or content description
     * of the element or of a clickable ancestor that holds a word of [Category.CALLS] ([LabelWords]) or "emergency" or
     * "SOS" ([EmergencyGuard]), and the requested label itself with such a word.
     */
    fun tapRefused(snapshot: ScreenSnapshot, index: Int?, label: String, phonePackages: Set<String>): Boolean {
        val front = ScreenTree.frontWindow(snapshot)?.packageName
        if (front == AgentFreeApps.KESTREL || front in phonePackages || front in EmergencyGuard.CONTACTS_PACKAGES) return true
        if (callOrEmergency(label)) return true
        if (index == null) return false
        val reached = listOf(index) + ScreenTree.ancestors(snapshot, index).filter { snapshot.elements[it].clickable }
        return reached.any { at ->
            val element = snapshot.elements[at]
            // emergencyNamed reads the view ID too, such as SystemUI's "emergency_button".
            EmergencyGuard.emergencyNamed(snapshot, at) || listOf(element.label, element.text, element.contentDescription).any(::callOrEmergency)
        }
    }

    private fun callOrEmergency(text: String?): Boolean = LabelWords.holds(text, Category.CALLS) || EmergencyGuard.namesEmergency(text)

    private const val SAMSUNG_GALLERY = "com.sec.android.gallery3d"

    /** A filmstrip item of Samsung Gallery's viewer, as the A71 names it: "Filmstrip 1 of 18". */
    private val FILMSTRIP = Regex("Filmstrip [0-9]+ of [0-9]+")

    /** The self-chats' fixed texts that agent-tree may keep (design D28). */
    val FIXED_SAFE = setOf("Saved Messages", "forward here to save", "Forward here to save.", "Message yourself", "My Notes")

    /** The labels of Quick Settings tiles that agent-tree may keep in SystemUI's windows. */
    val TILES = setOf(
        "Internet", "Wi-Fi", "Bluetooth", "Hotspot", "Mobile data", "Airplane mode", "Flashlight", "Location",
        "Do Not Disturb", "Auto-rotate", "Battery Saver", "Dark theme", "Mobile Hotspot", "Hotspot, Off", "Hotspot, On",
    )

    const val SYSTEM_UI = SystemUiIds.PACKAGE

    private val SPOKEN = setOf("yes", "no", "confirm", "cancel", "continue")
    private val DECLINING = setOf("no", "cancel")

    /** The answers that stop whatever asks, which need no question that takes them. */
    val STOPPING = setOf("cancel")
    private val PACKAGE = Regex("[A-Za-z0-9_.]{1,128}")

    private fun word(text: String?): String = text?.trim()?.replace(Regex("\\s+"), "_")?.ifEmpty { null } ?: "none"
}
