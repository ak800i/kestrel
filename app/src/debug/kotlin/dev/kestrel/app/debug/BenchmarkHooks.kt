package dev.kestrel.app.debug

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import dev.kestrel.app.AppGraph
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * The benchmark sessions' hooks (plan 9B), each refused outside a benchmark session on kestrel-aw. Their answers hold ids,
 * counts, kinds and times only, never a prompt, a reply or a screen's text; only `benchmark-transcript` writes a command's
 * run, into Kestrel's own files, from which `:tools:eval` pulls it, because every value on kestrel-aw is AndroidWorld's
 * fixture data (decision 19):
 * - `benchmark-attest --es session <id|new> --es bound <open|reopen|attempt> --es bootId <id> --el uptimeMs <ms> --es result pass`:
 *   keeps `:tools:eval`'s attestation of the device for that session and operation ([BenchmarkAttestation]).
 * - `benchmark-attempt --es session <id> --es attempt <id>`: `accepted tag=<t>` or `not-accepted commands-since=<n>`, from
 *   the session's own record (R2-1).
 * - `benchmark-fence --es session <id> --es attempt <id>`: records the attempt as fenced; `fenced=<id>` (R3-2).
 * - `benchmark-quiesce --es session <id> --es attempt <id>`: `quiet=yes|no run=<running|ended> queued=<n> pendingActions=<n>
 *   openQuestion=<kind|none> uptimeMs=<ms>` (R3-2).
 * - `benchmark-actions --es session <id> [--el since <uptime>]`: the session's action record by kinds and times.
 * - `benchmark-clock [--el utc <ms> | --ez clear true]`: sets the network time to the PC's UTC time, unsets it, or reads it
 *   (decision 8, [BenchmarkClock]); `clock=set skewMs=<device minus network time>` or `clock=device`. It needs no session.
 * - `benchmark-transcript --es session <id> --es tag <k> --es into <name>`: writes the tagged command's run as JSON lines into
 *   `files/benchmark-transcripts/<name>.jsonl` and answers `transcript=<path> lines=<n>`; the command's requests are in
 *   `files/benchmark-requests/<attempt>.jsonl` ([BenchmarkRequests]), which its run wrote.
 * - `benchmark-replay --es record <name> [--ei samples <n>] [--ez poll true]`: starts the replay of the request record that
 *   `:tools:eval` put into `files/benchmark-replays/<name>.jsonl`, with 1 to [BenchmarkReplays.MAX_SAMPLES] replies, and with
 *   `poll` reads whether it ended ([BenchmarkReplays]). It needs no session; it runs on kestrel-aw only.
 */
internal class BenchmarkHooks(private val graph: AppGraph, private val context: Context) {
    suspend fun run(command: String, extras: Bundle): String {
        if (command == "BENCHMARK_ATTEST") {
            return BenchmarkAttestation.current.attest(
                extras.getString(EXTRA_SESSION) ?: throw HookError("add --es session"),
                extras.getString(EXTRA_BOUND) ?: throw HookError("add --es bound"),
                extras.getString(EXTRA_BOOT_ID),
                if (extras.containsKey(EXTRA_UPTIME)) extras.getLong(EXTRA_UPTIME) else null,
                extras.getString(EXTRA_RESULT),
            )
        }
        if (command == "BENCHMARK_CLOCK") {
            graph.networkClock.use(BenchmarkClock.current)
            return BenchmarkClock.current.hook(if (extras.containsKey(EXTRA_UTC)) extras.getLong(EXTRA_UTC) else null, extras.getBoolean(EXTRA_CLEAR, false))
        }
        BenchmarkDevice.refusal()?.let { throw HookError("the benchmark hooks run only on kestrel-aw: $it") }
        if (command == "BENCHMARK_REPLAY") return replay(extras)
        val sessions = BenchmarkSessions.install(graph, context.filesDir)
        val session = extras.getString(EXTRA_SESSION) ?: throw HookError("add --es session with the benchmark session's id")
        sessions.overrides(session)
        return when (command) {
            "BENCHMARK_TRANSCRIPT" -> transcript(sessions, session, extras)
            "BENCHMARK_ATTEMPT" -> sessions.record(session).state(attempt(extras))
            "BENCHMARK_FENCE" -> attempt(extras).let { attempt -> sessions.change(session) { it.fence(attempt) to "fenced=$attempt" } }
            "BENCHMARK_QUIESCE" -> quiesce(sessions, session, attempt(extras))
            "BENCHMARK_ACTIONS" -> sessions.record(session).actionsText(if (extras.containsKey(EXTRA_SINCE)) extras.getLong(EXTRA_SINCE) else null)
            else -> throw HookError("unknown command '$command'")
        }
    }

    // Whether the attempt's run has ended, nothing of it is queued or acting, and it asks nothing.
    private suspend fun quiesce(sessions: BenchmarkSessions, session: String, attempt: String): String {
        val accepted = sessions.record(session).of(attempt)
        val number = accepted?.let { VoiceHooks.tags.tagged(it.tag)?.task }?.takeIf { it > 0 }
        val view = graph.conversations.view.value
        val ended = number == null || graph.conversations.outcome(number) != null
        val queued = if (accepted != null && number == null) 1 else 0
        val pendingActions = sessions.pendingActions(attempt)
        val asking = view.asking?.takeIf { number != null && view.command == number }
        val quiet = ended && queued == 0 && pendingActions == 0 && asking == null
        return BenchmarkQuiet(quiet, ended, queued, pendingActions, asking?.let(AgentHookAnswers::asking), SystemClock.elapsedRealtime()).line()
    }

    // The tagged command's run, read event by event from the record of the conversation that its tag names, into one file
    // of JSON lines.
    private suspend fun transcript(sessions: BenchmarkSessions, session: String, extras: Bundle): String {
        val tag = extras.getString(EXTRA_TAG) ?: throw HookError("add --es tag <tag>")
        val name = extras.getString(EXTRA_INTO)?.takeIf { NAME.matches(it) } ?: throw HookError("add --es into with a file name of letters, digits, '-' and '_'")
        if (sessions.record(session).accepted.none { it.tag == tag }) throw HookError("the tag $tag names no command of the benchmark session $session")
        val tagged = VoiceHooks.tags.tagged(tag)?.takeIf { it.task > 0 } ?: throw HookError("no task has the tag $tag")
        val place = tagged.place ?: throw HookError("the work of the tag $tag keeps no record in a conversation's transcript")
        val summaries = events(place.conversation).filter { it.command == place.record }
        if (summaries.isEmpty()) throw HookError("the transcript of the tag $tag is not there")
        val lines = mutableListOf<String>()
        for (summary in summaries) {
            val line = when (val details = graph.conversationTranscript.details(place.conversation, summary.seq)) {
                is EventDetails.Readable -> buildJsonObject {
                    put("seq", summary.seq)
                    put("kind", summary.kind?.wire ?: "unknown")
                    put("cut", details.cut)
                    put("event", JSON.encodeToJsonElement(TranscriptEvent.serializer(), details.event))
                }
                else -> buildJsonObject {
                    put("seq", summary.seq)
                    put("kind", summary.kind?.wire ?: "unknown")
                    put("event", JsonPrimitive(details::class.simpleName?.lowercase() ?: "unreadable"))
                }
            }
            lines += line.toString()
        }
        val file = File(context.filesDir, "$FOLDER/$name.jsonl")
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            file.writeText(lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n"))
        }
        return "transcript=files/$FOLDER/$name.jsonl lines=${lines.size}"
    }

    // Starts a replay, or with poll reads whether it ended.
    private fun replay(extras: Bundle): String {
        val name = extras.getString(EXTRA_RECORD)?.takeIf { NAME.matches(it) } ?: throw HookError("add --es record with a file name of letters, digits, '-' and '_'")
        val replays = BenchmarkReplays(graph, context)
        if (extras.getBoolean(EXTRA_POLL, false)) return replays.state(name)
        val samples = extras.getInt(EXTRA_SAMPLES, 1)
        if (samples !in 1..BenchmarkReplays.MAX_SAMPLES) throw HookError("add --ei samples with 1 to ${BenchmarkReplays.MAX_SAMPLES}")
        return replays.start(name, samples)
    }

    private suspend fun events(id: ConversationId): List<EventSummary> {
        val events = mutableListOf<EventSummary>()
        do {
            val page = graph.conversationTranscript.page(id, afterSeq = events.lastOrNull()?.seq ?: 0)
            events += page
        } while (page.size == TranscriptStore.PAGE)
        return events
    }

    private fun attempt(extras: Bundle): String =
        extras.getString(EXTRA_ATTEMPT)?.takeIf { BenchmarkAttestation.ATTEMPT.matches(it) } ?: throw HookError("add --es attempt with the attempt's id")

    companion object {
        val COMMANDS = setOf("BENCHMARK_CLOCK", "BENCHMARK_ATTEST", "BENCHMARK_ATTEMPT", "BENCHMARK_FENCE", "BENCHMARK_QUIESCE", "BENCHMARK_ACTIONS", "BENCHMARK_TRANSCRIPT", "BENCHMARK_REPLAY")
        private const val EXTRA_SESSION = "session"
        private const val EXTRA_BOUND = "bound"
        private const val EXTRA_BOOT_ID = "bootId"
        private const val EXTRA_UPTIME = "uptimeMs"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_ATTEMPT = "attempt"
        private const val EXTRA_SINCE = "since"
        private const val EXTRA_TAG = "tag"
        private const val EXTRA_INTO = "into"
        private const val EXTRA_UTC = "utc"
        private const val EXTRA_CLEAR = "clear"
        private const val EXTRA_RECORD = "record"
        private const val EXTRA_SAMPLES = "samples"
        private const val EXTRA_POLL = "poll"
        private const val FOLDER = "benchmark-transcripts"
        private val NAME = Regex("[A-Za-z0-9_-]{1,64}")
        private val JSON = Json { encodeDefaults = true }
    }
}

/** `benchmark-quiesce`'s answer (plan 9B, R3-2): quiet only when the run ended, nothing is queued or acting, and it asks nothing. */
internal data class BenchmarkQuiet(val quiet: Boolean, val ended: Boolean, val queued: Int, val pendingActions: Int, val asking: String?, val uptimeMillis: Long) {
    fun line(): String =
        "quiet=${if (quiet) "yes" else "no"} run=${if (ended) "ended" else "running"} queued=$queued pendingActions=$pendingActions " +
            "openQuestion=${asking ?: "none"} uptimeMs=$uptimeMillis"
}
