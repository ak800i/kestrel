package dev.kestrel.agent.loop

import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.tools.AgentCall

/**
 * The tools that talk with the owner (design D2 and D17 of sub-project 5): `ask_user` and `say`. They talk through the
 * run's [OwnerTalk]. Plan 7A moved them out of `TaskRun`; plan 8E moved the memory to [MemorySteps].
 */
internal class DialogueSteps(private val run: TaskRun) {
    suspend fun askUser(call: AgentCall.AskUser): Done {
        val text = when (val answer = run.talk.ask(run.spoken(call.question), AnswerKind.FREE)) {
            is Answer.Text -> answer.text
            is Answer.Number -> answer.n.toString()
            Answer.Yes -> "yes"
            Answer.No, Answer.Always, Answer.Silence, Answer.Interrupted -> null
        }
        if (text == null) return Done(call.tool, Outcome.NoAnswer)
        run.safety = run.safety.withOwnerWords(text)
        run.heard(text)
        // His answer is his own words, never cut (design 7.3 of sub-project 7).
        return Done(call.tool, Outcome.Answered, extra = Redacted.kestrel(OwnerLines.said(Redacted.of(run.redactor, text).text)))
    }

    suspend fun say(call: AgentCall.Say): Done {
        val text = run.spoken(call.text)
        run.talk.say(text)
        run.said += text
        return Done(call.tool, result = "said.", summary = "Step ${run.replies}: said something to the owner.", last = "said", progress = false)
    }

    override fun toString(): String = "DialogueSteps"
}
