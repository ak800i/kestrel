package dev.kestrel.app.debug

import java.util.Base64

/**
 * The run's answer to AndroidWorld's information tasks (plan 9B, decision 3): the exact answer of its `finish`, else its
 * summary, which are what the completion audit checked (`AgentCall.Finish.exact`), and the text of the last `say` of a run
 * that ended without a `finish`. `agent-task --ez answer true` gives it as base64 of
 * its UTF-8 text, so that any character survives the hook's line; only a benchmark session's command answers it.
 */
internal object BenchmarkAnswer {
    enum class From(val wire: String) { ANSWER("answer"), SUMMARY("summary"), SAY("say"), NONE("none") }

    data class Answer(val from: From, val text: String) {
        override fun toString(): String = "Answer(from=$from, ${text.length} chars)"
    }

    fun of(answer: String?, summary: String?, said: List<String>): Answer = when {
        answer != null -> Answer(From.ANSWER, answer)
        summary != null -> Answer(From.SUMMARY, summary)
        said.isNotEmpty() -> Answer(From.SAY, said.last())
        else -> Answer(From.NONE, "")
    }

    /** `answerFrom=<from> answer=<base64>`, empty for none. */
    fun line(answer: Answer): String = "answerFrom=${answer.from.wire} answer=${Base64.getEncoder().encodeToString(answer.text.toByteArray(Charsets.UTF_8))}"
}
