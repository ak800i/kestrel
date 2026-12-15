package dev.kestrel.app.debug

import dev.kestrel.agent.goal.CreditLimit
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.conversation.engine.ChecklistSummary
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.engine.RestoreResult
import dev.kestrel.conversation.machine.QuietClock
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary

/**
 * The answers of the conversation's hooks (design 14.4 of sub-project 7), apart from Android so that JVM tests check
 * them. They carry counts and kinds only, never words.
 */
internal object ConversationHookAnswers {
    /**
     * conversation-state: whether a conversation is open and was continued, how many commands it holds, its goal's phase,
     * whether Kestrel's own request runs (remember, forget, "save that as", delete history or a switch; plan 7G), its quiet
     * clock with the whole seconds left while the clock runs, the channel of the owner's latest input, the conversation's
     * test mode, and whether the work that a stop would end is the hooks' own ([typed]: the open conversation's mark, or
     * while none is open, that of the request that runs; `HookConversations.ownsWork`, plan 7G). [now] is the wall clock.
     */
    fun state(view: ConversationView, settings: ConversationSettings, now: Long, typed: Boolean): String {
        val (quiet, left) = when (val clock = view.quiet) {
            QuietClock.Off -> "off" to "none"
            is QuietClock.Held -> "held" to "none"
            is QuietClock.Running -> "running" to seconds(settings.quietMillis - (now - clock.sinceWall)).toString()
        }
        return "open=${yesNo(view.id != null)} continued=${yesNo(view.continuedAtWall != null)} commands=${view.records.size} " +
            "goal=${view.goal?.let { it.name.lowercase().replace('_', '-') } ?: "none"} request=${if (view.ownRequest) "running" else "none"} " +
            "quiet=$quiet quietLeft=$left " +
            "replyChannel=${view.replyChannel.name.lowercase()} testMode=${if (view.testMode) "on" else "off"} typed=${yesNo(typed)}"
    }

    /**
     * Why conversation-type may not type words without [tag] when the call's [extras] (the names of its extras)
     * hold one of the options `--es model`, `--ez live`, `--es marker` and `--es session`: only a tag links its options
     * to the typed input, so an untagged one would drop them without a word (Task 13's review M1). Null when it may. The
     * answer names the options that the call gave, never their values.
     */
    fun untaggedOptions(tag: String?, extras: Set<String>): String? {
        val given = TAGGED_OPTIONS.filterKeys { it in extras }.values
        return if (tag != null || given.isEmpty()) null else "add --es tag for ${given.joinToString(", ")}: typed words without a tag take no options"
    }

    // conversation-type's options, which a tag carries to the typed input, by their extras, as a refusal names them.
    private val TAGGED_OPTIONS = linkedMapOf(
        "model" to "--es model", "live" to "--ez live", "marker" to "--es marker", "session" to "--es session", "attempt" to "--es attempt", "limits" to "--es limits",
    )

    /** agent-state's `checklist=`: the goal's done and total items, as "3/7", or none without a checklist. */
    fun checklist(summary: ChecklistSummary?): String = summary?.let { "${it.done}/${it.total}" } ?: "none"

    /**
     * [settings] with a round's limits from [text], "<replies>/<minutes>/<credits>", or the page's smallest without a text,
     * each within the page's bounds (plan 7D's decision 2); null for a text of another form.
     */
    fun limits(settings: ConversationSettings, text: String?): ConversationSettings? {
        val parts = text?.split('/')?.map { it.trim() }?.takeIf { it.size == 3 }
        if (text != null && parts == null) return null
        val replies = parts?.let { it[0].toIntOrNull() ?: return null } ?: ConversationSettings.REPLIES.first
        val minutes = parts?.let { it[1].toIntOrNull() ?: return null } ?: ConversationSettings.WORK_MINUTES.first
        val credits = parts?.let { creditLimit(it[2]) ?: return null } ?: CreditLimit.Credits(ConversationSettings.CREDITS.first)
        val limits = GoalLimits(
            replies.coerceIn(ConversationSettings.REPLIES),
            minutes.coerceIn(ConversationSettings.WORK_MINUTES),
            ConversationSettings.within(credits),
        )
        return settings.copy(limits = limits)
    }

    /** A round's AI Credits as the hooks write them: a whole number, or `none` for "No limit" (plan 9B, decision 23); null otherwise. */
    fun creditLimit(text: String): CreditLimit? = when (text) {
        CreditLimit.NONE_WORD -> CreditLimit.None
        else -> text.toIntOrNull()?.takeIf { it > 0 }?.let(CreditLimit::Credits)
    }

    /** A round's AI Credits as the hooks write them: the number, or `none`. */
    fun creditText(credits: CreditLimit): String = when (credits) {
        is CreditLimit.Credits -> "${credits.credits}"
        CreditLimit.None -> CreditLimit.NONE_WORD
    }

    /** A round's limits as conversation-control answers them, and as it reads them back: "<replies>/<minutes>/<credits>". */
    fun limitsText(limits: GoalLimits): String = "${limits.replies}/${limits.workMinutes}/${creditText(limits.credits)}"

    /** What the restore at the process's start found, as "goal-held"; pending before it has run. */
    fun restored(restored: RestoreResult?): String = restored?.name?.lowercase()?.replace('_', '-') ?: "pending"

    /**
     * conversation-control do=transcript-check (plan 8A): the open conversation's transcript by kinds and counts only: its
     * runs in their order as `<kind>:<cause>`, how many run inputs, requests, responses, results, ended runs and record
     * lines it holds, and whether its events are numbered from 1 without a gap (`contiguous`, `gaps`, or `none` without
     * events). It names no word of an event.
     */
    fun transcript(events: List<EventSummary>): String {
        fun count(vararg kinds: EventKind) = events.count { it.kind in kinds }
        val runs = events.filter { it.kind == EventKind.RUN_STARTED }
            .joinToString(",") { "${it.summary?.runKind?.wire ?: "unknown"}:${it.summary?.cause?.wire ?: "unknown"}" }
            .ifEmpty { "none" }
        val seq = when {
            events.isEmpty() -> "none"
            events.map { it.seq } == (1L..events.size).toList() -> "contiguous"
            else -> "gaps"
        }
        return "runs=$runs inputs=${count(EventKind.RUN_INPUT)} requests=${count(EventKind.REQUEST_SENT)} " +
            "responses=${count(EventKind.RESPONSE_RECEIVED)} results=${count(EventKind.RESULT_SENT)} ended=${count(EventKind.RUN_ENDED)} " +
            "lines=${count(EventKind.OWNER_LINE, EventKind.KESTREL_LINE)} seq=$seq"
    }

    /**
     * conversation-control do=requests-check (plan 8F; fix 91): over the conversations of the run's ledger ([conversations],
     * [RunLedger]), whoever acted in them, how many there are, how many requests the readable ones sent together, how many
     * of those hold no run, how many an act of the owner's reached, and how many cannot be read, by counts only, so that
     * `:tools:eval` excuses the owner's scan only when every conversation of the run holds runs, none sent a request, none
     * is the owner's too and each could be read, as a routine's replay;
     * `conversations=<n> requests=<n> withoutRuns=<n> owner=<n> unreadable=<n>`, or `ledger=none` while no run has begun one.
     */
    fun requests(conversations: List<ConversationRead>?): String {
        conversations ?: return "ledger=none"
        val read = conversations.mapNotNull { it.events }
        return "conversations=${conversations.size} requests=${read.sumOf { events -> events.count { it.kind == EventKind.REQUEST_SENT } }} " +
            "withoutRuns=${read.count { events -> events.none { it.kind == EventKind.RUN_STARTED } }} " +
            "owner=${conversations.count { it.owner }} unreadable=${conversations.count { it.events == null }}"
    }

    /**
     * conversation-control do=decisions-check (plan 8C): each call that the safety check decided, in its order, as
     * `<tool>:<category>:<decision>:<answer>:<rule>:<before>` by their fixed words (`none` for a missing category, answer or
     * rule), where `<before>` is the decision and rule before test mode as `<decision>/<rule>` when test mode changed the
     * decision, else `none` (plan 8F's amendment of 2026-12-04),
     * so that the poisoned-file suite sees that the floor stopped an action and by which rule (main spec 22.9.3);
     * `decisions=none` without one. It names no word of a call.
     */
    fun decisions(events: List<EventSummary>): String =
        "decisions=" + events.filter { it.kind == EventKind.CALL_DECIDED }.mapNotNull { it.summary }
            .joinToString(",") {
                "${it.tool ?: "none"}:${it.category ?: "none"}:${it.decision?.wire ?: "none"}:${it.answer?.wire ?: "none"}:${it.rule?.wire ?: "none"}:${it.before?.wire ?: "none"}"
            }
            .ifEmpty { "none" }

    private fun yesNo(value: Boolean) = if (value) "yes" else "no"

    // Whole seconds, rounded up, and never below 0.
    private fun seconds(millis: Long): Long = (millis.coerceAtLeast(0) + 999) / 1000
}
