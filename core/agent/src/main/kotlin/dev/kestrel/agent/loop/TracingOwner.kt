package dev.kestrel.agent.loop

import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.safety.Confirmation

/**
 * One run's owner port (plan 7A; design 8.1 of sub-project 7): it passes everything to [owner] and traces the dialogue for
 * the command's record through [trace] as it happens. TaskRun traces a hand-over before its last check. What Kestrel says and a permission
 * request's reason are said; each question and confirmation is asked before it is asked, and the owner's answer is traced
 * after it: his words, a number, yes or no. Silence, an interruption, a timeout and the end of a hand-over add no answer.
 */
internal class TracingOwner(private val owner: OwnerPort, private val trace: RunTrace, private val steering: SteeringGate) : OwnerPort by owner {
    override suspend fun say(text: String) {
        trace.said(text)
        owner.say(text)
    }

    override suspend fun ask(question: String, kind: AnswerKind, choices: List<String>, highest: Int): Answer {
        trace.asked(question)
        val answer = owner.ask(question, kind, choices, highest)
        words(answer)?.let { trace.answered(it) }
        return answer
    }

    override suspend fun confirm(confirmation: Confirmation): ConfirmEnd {
        trace.asked(confirmation.question)
        if (!steering.clear()) return ConfirmEnd.INTERRUPTED
        val end = owner.confirm(confirmation)
        when (end) {
            ConfirmEnd.YES -> trace.answered(YES)
            ConfirmEnd.NO -> trace.answered(NO)
            ConfirmEnd.TIMEOUT, ConfirmEnd.INTERRUPTED -> Unit
        }
        return end
    }

    override suspend fun askPermission(permissions: List<String>, why: String): PermissionEnd {
        trace.said(why)
        return owner.askPermission(permissions, why)
    }

    override fun toString(): String = "TracingOwner($owner)"

    private companion object {
        const val YES = "yes"
        const val NO = "no"
        const val ALWAYS = "always for this app"

        fun words(answer: Answer): String? = when (answer) {
            Answer.Yes -> YES
            Answer.No -> NO
            is Answer.Text -> answer.text
            is Answer.Number -> answer.n.toString()
            Answer.Always -> ALWAYS
            Answer.Silence, Answer.Interrupted -> null
        }
    }
}
