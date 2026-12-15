package dev.kestrel.app.debug

import java.util.Base64

/**
 * The run's answer to AndroidWorld's information tasks (plan 9B, decision 3): the text of its last `say`, which is what the
 * owner would hear, and when it has none, the summary of its `finish`. `agent-task --ez answer true` gives it as base64 of
 * its UTF-8 text, so that any character survives the hook's line; only a benchmark session's command answers it.
 */
internal object BenchmarkAnswer {
    enum class From(val wire: String) { SAY("say"), SUMMARY("summary"), NONE("none") }

    data class Answer(val from: From, val text: String) {
        override fun toString(): String = "Answer(from=$from, ${text.length} chars)"
    }

    fun of(said: List<String>, summary: String?): Answer = when {
        said.isNotEmpty() -> Answer(From.SAY, said.last())
        summary != null -> Answer(From.SUMMARY, summary)
        else -> Answer(From.NONE, "")
    }

    /** `answerFrom=<from> answer=<base64>`, empty for none. */
    fun line(answer: Answer): String = "answerFrom=${answer.from.wire} answer=${Base64.getEncoder().encodeToString(answer.text.toByteArray(Charsets.UTF_8))}"
}
