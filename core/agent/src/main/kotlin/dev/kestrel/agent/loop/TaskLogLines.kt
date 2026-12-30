package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.safety.HandOverKind
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** What an entry of a task in the activity log says, for the page that shows the log in plain words. toString prints no words. */
sealed interface TaskLogLine {
    /** A run's start with the owner's [text]; a resumed task starts again with the same words. */
    class Request(val text: String) : TaskLogLine

    data object RoutineMatched : TaskLogLine

    data object SwitchedModel : TaskLogLine

    /** A step's result [line], as [StepResult.line] made it. */
    class Step(val tool: String, val line: String) : TaskLogLine

    class Question(val question: String, val answer: ConfirmEnd) : TaskLogLine

    data class HandedOver(val kind: HandOverKind) : TaskLogLine

    /** Test mode refused what the safety check would not have refused without it. */
    data object StoppedByTestMode : TaskLogLine

    class End(val end: EndReason, val steps: Int, val workMillis: Long, val summary: String?) : TaskLogLine

    data class ProviderFailed(val error: ProviderError?) : TaskLogLine

    /** An entry that only its own text explains. */
    data object Other : TaskLogLine
}

/**
 * The forms of a task's entries in the activity log (design D25 of sub-project 5): the run writes them with these functions,
 * and the log's page reads them back with [note], [action], [safety] and [error], so that each form stands in one place. The
 * entries are stored and exported in these forms, and entries of an earlier version stay readable for the log's 7 days.
 */
object TaskLogLines {
    const val ROUTINE_MATCHED = "routine matched"
    const val SWITCHED = "switched to the versatile model"
    private const val REQUEST = "request: "
    private const val PROVIDER = "provider: "
    private const val HAND_OVER = "HandOver("
    private const val BLOCK = "Block"

    // Android's regular expressions, unlike the JVM's, need every closing brace and bracket escaped.
    private val STEP = Regex("^(?:routine )?([a-z_]+): (Result \\(step \\d+\\): .*) \\(\\d+ ms\\)$", RegexOption.DOT_MATCHES_ALL)
    private val QUESTION = Regex("^question: (.*) answer: ([A-Z]+)$", RegexOption.DOT_MATCHES_ALL)
    private val DECISION = Regex("^[a-z_]+: category=\\S+ sources=\\[.*\\] beforeTestMode=(\\S+) decision=(\\S+)$")
    private val END = Regex("^end=([A-Z_]+) steps=(\\d+) workMs=(\\d+) .*? summary: (.*) ledger: .*$", RegexOption.DOT_MATCHES_ALL)
    private val FAIL = Regex("(?:^|; )fail (\\{.*\\})(?:; |$)", RegexOption.DOT_MATCHES_ALL)

    fun request(text: String): String = REQUEST + text

    fun step(tool: String, line: String, millis: Long, routine: Boolean = false): String = "${if (routine) "routine " else ""}$tool: $line ($millis ms)"

    fun question(question: String, answer: ConfirmEnd): String = "question: $question answer: $answer"

    fun decision(tool: String, category: String, sources: List<Any>, beforeTestMode: String, decision: String): String =
        "$tool: category=$category sources=$sources beforeTestMode=$beforeTestMode decision=$decision"

    fun handOver(kind: HandOverKind): String = "$HAND_OVER$kind)"

    fun providerFailed(error: ProviderError): String = PROVIDER + error

    fun end(report: TaskReport, redact: (String) -> String): String =
        "end=${report.end} steps=${report.steps} workMs=${report.workMillis} credits=${report.credits} " +
            "in=${report.inputTokens} out=${report.outputTokens} cacheRead=${report.cacheRead} cacheWrite=${report.cacheWrite} " +
            "summary: ${report.summary?.let(redact).orEmpty()} ledger: ${report.ledger.joinToString("; ") { redact(it) }}"

    /** An entry of the kind note: a run's start, its routine or its end. */
    fun note(text: String): TaskLogLine {
        if (text.startsWith(REQUEST)) return TaskLogLine.Request(text.removePrefix(REQUEST))
        if (text == ROUTINE_MATCHED) return TaskLogLine.RoutineMatched
        val (name, steps, work, summary) = END.find(text)?.destructured ?: return TaskLogLine.Other
        val end = EndReason.entries.firstOrNull { it.name == name } ?: return TaskLogLine.Other
        return TaskLogLine.End(end, steps.toIntOrNull() ?: 0, work.toLongOrNull() ?: 0, summary.takeIf { it.isNotBlank() })
    }

    fun action(text: String): TaskLogLine {
        if (text == SWITCHED) return TaskLogLine.SwitchedModel
        val (tool, line) = STEP.find(text)?.destructured ?: return TaskLogLine.Other
        return TaskLogLine.Step(tool, line)
    }

    fun safety(text: String): TaskLogLine {
        QUESTION.find(text)?.destructured?.let { (question, name) ->
            val answer = ConfirmEnd.entries.firstOrNull { it.name == name } ?: return TaskLogLine.Other
            return TaskLogLine.Question(question, answer)
        }
        val (before, decision) = DECISION.find(text)?.destructured ?: return TaskLogLine.Other
        val handed = HandOverKind.entries.firstOrNull { decision == handOver(it) }
        return when {
            handed != null -> TaskLogLine.HandedOver(handed)
            decision == BLOCK && before != BLOCK -> TaskLogLine.StoppedByTestMode
            else -> TaskLogLine.Other
        }
    }

    fun error(text: String): TaskLogLine = if (text.startsWith(PROVIDER)) TaskLogLine.ProviderFailed(provider(text.removePrefix(PROVIDER))) else TaskLogLine.Other

    /** Why the model gave up, from its reply's entry [text] that calls `fail`; null for any other reply. */
    fun failReason(text: String): String? = FAIL.find(text)?.groupValues?.get(1)?.let { arguments ->
        try {
            (Json.parseToJsonElement(arguments).jsonObject["reason"] as? JsonPrimitive)?.content
        } catch (e: SerializationException) {
            null
        }
    }

    // A provider's error by its text form, with the parts of it that decide its sentence.
    private fun provider(text: String): ProviderError? {
        val status = Regex("status=(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val code = Regex("code=([^,)]+)").find(text)?.groupValues?.get(1)?.takeUnless { it == "null" }
        val id = Regex("providerId=([^,)]+)").find(text)?.groupValues?.get(1).orEmpty()
        return when (val name = text.substringBefore('(')) {
            "SignInExpired" -> ProviderError.SignInExpired(id)
            "SignInSwitchedOff" -> ProviderError.SignInSwitchedOff(id)
            "RateLimited" -> ProviderError.RateLimited(null, code)
            "ServerError" -> ProviderError.ServerError(status)
            "QuotaOrPolicy" -> ProviderError.QuotaOrPolicy(status, code)
            "BadRequest" -> ProviderError.BadRequest(status, code)
            else -> PLAIN_ERRORS.firstOrNull { it.toString() == name }
        }
    }

    private val PLAIN_ERRORS = listOf(
        ProviderError.Unauthorized, ProviderError.CredentialUnavailable, ProviderError.ModelUnavailable, ProviderError.Timeout, ProviderError.Unreachable,
        ProviderError.NotAllowed, ProviderError.LocalNetworkNotAllowed, ProviderError.BadCredential, ProviderError.Malformed,
    )
}
