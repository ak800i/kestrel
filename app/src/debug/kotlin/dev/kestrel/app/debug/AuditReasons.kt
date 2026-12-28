package dev.kestrel.app.debug

import dev.kestrel.agent.loop.Audit
import dev.kestrel.agent.loop.CompletionAudits
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse

/**
 * Why the completion audit rejected the claims of the evaluation's run under way, in debug builds only, for agent-task's
 * `auditRejected=`. A reason is the model's text and can hold what the screen or the owner said, so only the words of the
 * audit's own rules and a few [GLUE] words stay, with the numbers of steps; every other stretch of words is one `*`.
 */
internal object AuditReasons {
    private const val MOST = 12
    private const val HIDDEN = "*"
    private const val STEP = "step"
    private val GLUE = setOf(
        "not", "no", "does", "do", "did", "is", "are", "was", "were", "has", "have", "had", "but", "only", "than", "instead", "because", "without", "missing", "say", "says", "said",
        "give", "gives", "given", "contain", "contains", "include", "includes", "incomplete", "omits", "omitted", "full", "whole", "text", "read", "aloud", "heard", "page", "wrong", "year", "recipe",
    )
    private val reasons = mutableListOf<String>()

    /** A new run begins (requests-begin). */
    @Synchronized
    fun begin() = reasons.clear()

    /** Keeps the reason of [response] when [request] is an audit's and it rejected the claim. */
    @Synchronized
    fun note(request: ChatRequest, response: ChatResponse) {
        if (reasons.size >= MOST || !CompletionAudits.isAudit(request)) return
        val audit = CompletionAudits.verdict(response) as? Audit.Rejected ?: return
        val known = GLUE + Normalizer.words(request.system.orEmpty())
        reasons += (listOf(audit.reason) + audit.missing).joinToString(";") { masked(it, known) }
    }

    /** The run's rejections in their order, `none` of them as null; `;` parts a reason from what it misses, `|` two rejections. */
    @Synchronized
    fun line(): String? = reasons.joinToString("|").ifEmpty { null }

    private fun masked(text: String, known: Set<String>): String {
        val words = Normalizer.words(text)
        val shown = words.mapIndexed { index, word ->
            val step = word.length <= 2 && word.all(Char::isDigit) && words.getOrNull(index - 1) == STEP
            if (step || (word.all(Char::isLetter) && word in known)) word else HIDDEN
        }
        return shown.filterIndexed { index, word -> word != HIDDEN || shown.getOrNull(index - 1) != HIDDEN }.joinToString("_")
    }
}
