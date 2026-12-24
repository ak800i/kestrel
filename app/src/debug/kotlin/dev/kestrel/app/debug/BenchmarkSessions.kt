package dev.kestrel.app.debug

import android.os.SystemClock
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.port.RequestRecorder
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.app.AppGraph
import dev.kestrel.app.agent.BenchmarkActionGate
import dev.kestrel.app.agent.BenchmarkRounds
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.debug.TestHooks.HookError
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The benchmark sessions of plan 9B in a debug build: the evaluation sessions whose overrides say `benchmark`, which only a
 * verified kestrel-aw opens ([BenchmarkDevice]). It reads and changes each session's [BenchmarkRecord] under one lock of
 * the process, so that an acceptance is stored before its command is queued and a fence before a stop, and it is the
 * [BenchmarkRounds] that the debug hooks install into the rounds ([install]): a round lifts test mode only on this device
 * for a command that consumed its attestation, takes the command's own limits, is refused once its attempt is fenced, and
 * each of its screen actions is checked against the fence right before it is dispatched, and recorded.
 */
internal class BenchmarkSessions(
    private val graph: AppGraph,
    private val attestations: BenchmarkAttestation,
    private val uptime: () -> Long,
    private val files: File,
) : BenchmarkRounds {
    private val lock = Mutex()

    // The actions of each attempt that passed the gate and have not ended yet.
    private val pending = ConcurrentHashMap<String, AtomicInteger>()

    /** The overrides of [session], an open benchmark session; throws [HookError] for any other session. */
    suspend fun overrides(session: String): RoundOverrides {
        val settings = EvaluationSessions.of(graph).settings(session) ?: throw HookError("the session $session is not open")
        val overrides = settings.get(EvaluationSessions.OVERRIDES)
        if (!overrides.benchmark) throw HookError("the session $session is no benchmark session")
        return overrides
    }

    /** [session]'s record, read under the lock. */
    suspend fun record(session: String): BenchmarkRecord = lock.withLock { read(session) }

    /** Changes [session]'s record with [change] under the lock and stores it; returns what [change] answered. */
    suspend fun <T> change(session: String, change: (BenchmarkRecord) -> Pair<BenchmarkRecord, T>): T = lock.withLock {
        val (changed, answer) = change(read(session))
        settings(session).set(BenchmarkRecord.KEY, changed)
        answer
    }

    /** The actions of [attempt] that passed the gate and have not ended. */
    fun pendingActions(attempt: String): Int = pending[attempt]?.get() ?: 0

    override suspend fun liftsTestMode(options: Map<String, String>, context: CustomizationContext): Boolean {
        val session = (context as? CustomizationContext.Evaluation)?.session ?: return false
        return BenchmarkDevice.refusal() == null && attestations.consumedBy(session, options[ATTEMPT])
    }

    override fun limits(options: Map<String, String>): GoalLimits? = options[LIMITS]?.let(::limitsOf)

    override suspend fun refused(options: Map<String, String>, context: CustomizationContext): Boolean {
        val session = (context as? CustomizationContext.Evaluation)?.session ?: return false
        val attempt = options[ATTEMPT] ?: return false
        return attempt in record(session).fenced
    }

    override fun actions(options: Map<String, String>, context: CustomizationContext): BenchmarkActionGate? {
        val session = (context as? CustomizationContext.Evaluation)?.session ?: return null
        val attempt = options[ATTEMPT] ?: return null
        return object : BenchmarkActionGate {
            override suspend fun allows(action: ScreenAction): Boolean {
                val kind = action::class.simpleName.orEmpty().lowercase()
                return change(session) { record ->
                    val performed = attempt !in record.fenced
                    val outcome = if (performed) BenchmarkRecord.PERFORMED else BenchmarkRecord.DROPPED
                    if (performed) pending.getOrPut(attempt) { AtomicInteger() }.incrementAndGet()
                    record.acted(BenchmarkRecord.Action(attempt, kind, uptime(), outcome)) to performed
                }
            }

            override fun ended(action: ScreenAction) {
                pending[attempt]?.decrementAndGet()
            }
        }
    }

    override fun requests(options: Map<String, String>, context: CustomizationContext): RequestRecorder? {
        if (context !is CustomizationContext.Evaluation) return null
        val attempt = options[ATTEMPT] ?: return null
        return BenchmarkRequests.FileRecorder(requestsFile(files, attempt))
    }

    private suspend fun read(session: String): BenchmarkRecord = settings(session).get(BenchmarkRecord.KEY)

    private suspend fun settings(session: String) = EvaluationSessions.of(graph).settings(session) ?: throw HookError("the session $session is not open")

    override fun toString(): String = "BenchmarkSessions"

    companion object {
        /** A benchmark command's options (plan 9B), which conversation-type gives its input: its attempt's id and its own limits. */
        const val ATTEMPT = "benchmarkAttempt"
        const val LIMITS = "benchmarkLimits"

        // The process's one instance, which [install] makes and installs once.
        @Volatile
        private var installed: BenchmarkSessions? = null

        /** Installs the benchmark rounds into [graph]'s rounds once, with Kestrel's [files] folder, and returns them. */
        @Synchronized
        fun install(graph: AppGraph, files: File): BenchmarkSessions = installed ?: BenchmarkSessions(graph, BenchmarkAttestation.current, SystemClock::elapsedRealtime, files).also {
            graph.goalEnvironment.benchmark = it
            installed = it
        }

        /**
         * A command's limits as `conversation-type --es limits` gives them: `replies=<n>,minutes=<m>,credits=<c|none>`,
         * with n from 1 to 500 (decision 23); null for any other text.
         */
        fun limitsOf(text: String): GoalLimits? {
            val pairs = text.split(',').map { it.split('=', limit = 2) }.takeIf { parts -> parts.all { it.size == 2 } }?.associate { it[0].trim() to it[1].trim() } ?: return null
            if (pairs.keys != setOf("replies", "minutes", "credits")) return null
            val replies = pairs.getValue("replies").toIntOrNull()?.takeIf { it in 1..MAX_REPLIES } ?: return null
            val minutes = pairs.getValue("minutes").toIntOrNull()?.takeIf { it > 0 } ?: return null
            val credits = ConversationHookAnswers.creditLimit(pairs.getValue("credits")) ?: return null
            return GoalLimits(replies, minutes, credits)
        }

        /** The record of [attempt]'s requests in Kestrel's [files] folder ([BenchmarkRequests]), which :tools:eval pulls and removes. */
        fun requestsFile(files: File, attempt: String): File = File(files, "$REQUESTS/$attempt.jsonl")

        /** The folder of the requests' records under Kestrel's files folder. */
        const val REQUESTS = "benchmark-requests"

        /** The most replies that a benchmark command's limits may give, the most that a round allows by default. */
        const val MAX_REPLIES = 500
    }
}
