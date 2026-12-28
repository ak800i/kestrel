package dev.kestrel.app.debug

import android.content.Context
import android.os.Build
import android.os.Bundle
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.conversation.InputIds
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.TestModeOverride
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.conversation.engine.PastDeletion
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TranscriptStore

/**
 * The conversation's hooks (design 14.4 of sub-project 7): conversation-state reads the open conversation and whether
 * Kestrel's own request runs,
 * conversation-control starts a new one, ends the quiet time (with expire-typed only of the hooks' own conversation),
 * sets a round's limits, says what the restore found or counts the open conversation's transcript (plan 8A), and
 * conversation-type types words as the owner does on the conversation screen (plan 7F). The answers never contain words.
 */
internal class ConversationHooks(private val graph: AppGraph, private val context: Context) {
    suspend fun run(command: String, extras: Bundle): String = when (command) {
        "CONVERSATION_STATE" -> {
            val view = graph.conversations.view.value
            ConversationHookAnswers.state(view, graph.settings.get(SettingKeys.CONVERSATIONS), System.currentTimeMillis(), HookConversations.ownsWork(view.id))
        }
        "CONVERSATION_CONTROL" -> control(extras)
        "CONVERSATION_TYPE" -> type(extras)
        else -> throw HookError("unknown command '$command'")
    }

    // The words go through the text channel, which reads them as the screen does; a tag names the conversation's command
    // that they start, as voice heard's does, with the same options. "yes, call" is refused off the emulator (plan 4D).
    // A conversation that the command's work opens becomes the hooks' own, which delete-typed deletes, by the one rule of
    // the conversation's steps (Task 13a's CommandTags.onConversationStep); one that the command joins, which may be the
    // owner's, does not (review N4, review B-I2). The callers send "do new" first. Options without a tag are refused, because
    // only a tag carries them to the input.
    private suspend fun type(extras: Bundle): String {
        val text = extras.getString(EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: throw HookError("add --es text with the words to type")
        if (VoiceHooks.refused(text, Build.HARDWARE)) throw HookError(VoiceHooks.YES_CALL_REFUSED)
        val tag = extras.getString(EXTRA_TAG)
        ConversationHookAnswers.untaggedOptions(tag, extras.keySet())?.let { throw HookError(it) }
        val channel = graph.textChannel
        val input = channel.read(text) ?: throw HookError("add --es text with the words to type")
        val live = if (extras.containsKey(EXTRA_LIVE)) extras.getBoolean(EXTRA_LIVE, false) else null
        val options = VoiceHooks.taskOptions(extras.getString(EXTRA_MODEL), live, extras.getString(EXTRA_MARKER), extras.getString(EXTRA_SESSION))
        val session = extras.getString(EXTRA_SESSION)
        val benchmark = session?.let { benchmarkSession(it) }
        if (benchmark == null) {
            if (extras.containsKey(EXTRA_ATTEMPT) || extras.containsKey(EXTRA_LIMITS)) throw HookError("--es attempt and --es limits are a benchmark session's command's")
            channel.submit(if (tag != null) VoiceHooks.typed(graph, tag, input, options) else VoiceHooks.untagged(graph, input))
            return "typed read=${VoiceHooks.kindOf(input)}" + (tag?.let { " tag=$it" } ?: "")
        }
        return benchmarkCommand(benchmark, session, tag ?: throw HookError("add --es tag for a benchmark session's command"), input, options, extras)
    }

    // A benchmark session's overrides, or null for any other session (plan 9B).
    private suspend fun benchmarkSession(session: String): RoundOverrides? =
        EvaluationSessions.of(graph).settings(session)?.get(EvaluationSessions.OVERRIDES)?.takeIf { it.benchmark }

    // Plan 9B, R2-1 and decision 23: a benchmark session's command, on a verified kestrel-aw only, with its attempt's id and
    // its own limits. With test mode off it consumes the device's attestation of the attempt. Its acceptance is stored in
    // the session's own record before the command is queued, and only then answered; an attempt that was accepted or
    // fenced before starts nothing.
    private suspend fun benchmarkCommand(overrides: RoundOverrides, session: String, tag: String, input: OwnerInput, options: Map<String, String>, extras: Bundle): String {
        BenchmarkDevice.refusal()?.let { throw HookError("a benchmark session runs only on kestrel-aw: $it") }
        val attempt = extras.getString(EXTRA_ATTEMPT)?.takeIf { BenchmarkAttestation.ATTEMPT.matches(it) } ?: throw HookError("add --es attempt with the attempt's id")
        val limitsText = extras.getString(EXTRA_LIMITS) ?: throw HookError("add --es limits replies=<n>,minutes=<m>,credits=<c|none>")
        BenchmarkSessions.limitsOf(limitsText) ?: throw HookError("add --es limits replies=<1 to ${BenchmarkSessions.MAX_REPLIES}>,minutes=<m>,credits=<c|none>")
        val sessions = BenchmarkSessions.install(graph, context.filesDir)
        sessions.record(session).refusal(attempt)?.let { return "refused=$it" }
        if (overrides.testMode == TestModeOverride.OFF && !BenchmarkAttestation.current.consume(session, attempt)) {
            throw HookError("a command of a benchmark session with test mode off needs the device's fresh attestation of its attempt (benchmark-attest)")
        }
        val accepted = sessions.change(session) { record ->
            when (val refusal = record.refusal(attempt)) {
                null -> record.accept(attempt, tag, System.currentTimeMillis()) to null
                else -> record to refusal
            }
        }
        accepted?.let { return "refused=$it" }
        val benchmarkOptions = options + (BenchmarkSessions.ATTEMPT to attempt) + (BenchmarkSessions.LIMITS to limitsText)
        graph.textChannel.submit(VoiceHooks.typed(graph, tag, input, benchmarkOptions))
        return "typed accepted=$attempt read=${VoiceHooks.kindOf(input)} tag=$tag"
    }

    private suspend fun control(extras: Bundle): String = when (Control.CHOICE.of(extras.getString(EXTRA_DO))) {
        // As the owner's "Kestrel, new conversation" (design 6.8 of sub-project 7): while a goal is open, Kestrel says that
        // it must stop first.
        Control.NEW -> {
            graph.conversations.submit(VoiceHooks.untagged(graph, OwnerInput(InputIds.next(), InputChannel.VOICE, InputIntent.NewConversation, System.currentTimeMillis())))
            "new=sent"
        }
        // The quiet time ends at once if its clock runs, so that a test need not wait for it.
        Control.EXPIRE -> {
            graph.conversations.endQuietTime()
            "expire=sent"
        }
        // Only the hooks' own conversation (plan 7G): the conversation's loop checks the mark at the moment that it ends the
        // quiet time, so a conversation that the owner opened or that an act of his reached is never ended.
        Control.EXPIRE_TYPED -> if (graph.conversations.endQuietTimeIf(HookConversations::owns)) "expire=sent" else "expire=not-typed"
        Control.LIMITS -> limits(extras.getString(EXTRA_LIMITS))
        // A pure read of the stored limits, so that a test's restore asks Kestrel whether its change reached it (plan 7G).
        Control.LIMITS_CHECK -> "limits=${ConversationHookAnswers.limitsText(graph.settings.get(SettingKeys.CONVERSATIONS).roundLimits)}"
        Control.RESTORE_CHECK -> "restored=${ConversationHookAnswers.restored(graph.conversations.restored)}"
        // The open conversation's transcript by kinds and counts only (plan 8A), which :tools:eval's restart task reads.
        Control.TRANSCRIPT_CHECK -> ConversationHookAnswers.transcript(transcriptOf(graph.conversations.view.value.id))
        // A run of :tools:eval begins its ledger before its first command (plan 8F's fix 91), which drops earlier runs'.
        Control.REQUESTS_BEGIN -> if (RunLedger.begin()) "ledger=begun".also { AuditReasons.begin() } else throw HookError("the hooks' rule has not started")
        // The requests of the run's conversations in its ledger (plan 8F's fix 91), also those that an act of the owner's
        // reached, which a run of :tools:eval reads before its restores delete them, whatever conversation is open now.
        Control.REQUESTS_CHECK -> ConversationHookAnswers.requests(RunLedger.reads { transcriptOf(it) })
        // The decided calls of the hooks' latest conversation (plan 8C): the open one when it is theirs, else the newest
        // that they opened, so that a run's check reads its own calls also after its conversation closed.
        Control.DECISIONS_CHECK -> ConversationHookAnswers.decisions(
            transcriptOf(graph.conversations.view.value.id?.takeIf(HookConversations::owns) ?: HookConversations.all().lastOrNull()),
        )
        // The conversations that the hooks opened (HookConversations), never the owner's: each closed one is deleted and its
        // mark cleared, and one that is open or failed stays marked for a later call.
        Control.DELETE_TYPED -> {
            val ended = HookConversations.all().associateWith { graph.conversations.deletePast(it) }
            HookConversations.forget(ended.filterValues { it == PastDeletion.DELETED }.keys)
            "deleted=${ended.values.count { it == PastDeletion.DELETED }} open=${ended.values.count { it == PastDeletion.OPEN }} " +
                "failed=${ended.values.count { it == PastDeletion.FAILED }}"
        }
    }

    // Every summary of [id]'s transcript, a page at a time; none while no conversation is open.
    private suspend fun transcriptOf(id: ConversationId?): List<EventSummary> {
        id ?: return emptyList()
        val events = mutableListOf<EventSummary>()
        do {
            val page = graph.conversationTranscript.page(id, afterSeq = events.lastOrNull()?.seq ?: 0)
            events += page
        } while (page.size == TranscriptStore.PAGE)
        return events
    }

    // The page's smallest limits, or with --es limits those that a check stored before, so that it can put them back.
    private suspend fun limits(text: String?): String {
        val stored = graph.settings.get(SettingKeys.CONVERSATIONS)
        val changed = ConversationHookAnswers.limits(stored, text)
            ?: throw HookError("add --es limits <replies>/<minutes>/<credits>, or no limits for the page's smallest")
        graph.settings.set(SettingKeys.CONVERSATIONS, changed)
        return "limits=${ConversationHookAnswers.limitsText(changed.roundLimits)} was=${ConversationHookAnswers.limitsText(stored.roundLimits)}"
    }

    /** conversation-control's `--es do`, by its words. */
    enum class Control(val word: String) {
        NEW("new"),
        EXPIRE("expire"),
        EXPIRE_TYPED("expire-typed"),
        LIMITS("limits"),
        LIMITS_CHECK("limits-check"),
        RESTORE_CHECK("restore-check"),
        TRANSCRIPT_CHECK("transcript-check"),
        DECISIONS_CHECK("decisions-check"),
        REQUESTS_BEGIN("requests-begin"),
        REQUESTS_CHECK("requests-check"),
        DELETE_TYPED("delete-typed"),
        ;

        companion object {
            val CHOICE = HookChoice("do", entries.associateBy { it.word })
        }
    }

    companion object {
        private const val EXTRA_ATTEMPT = "attempt"
        val COMMANDS = setOf("CONVERSATION_STATE", "CONVERSATION_CONTROL", "CONVERSATION_TYPE")
        private const val EXTRA_DO = "do"
        private const val EXTRA_LIMITS = "limits"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_TAG = "tag"
        private const val EXTRA_MODEL = "model"
        private const val EXTRA_LIVE = "live"
        private const val EXTRA_MARKER = "marker"
        private const val EXTRA_SESSION = "session"
    }
}
