package dev.kestrel.conversation.channel

import dev.kestrel.agent.port.WaitFor
import dev.kestrel.conversation.model.ChannelAnswer

/**
 * The conversation's own dialogue with the owner, outside a goal's run (design 5.3 of sub-project 7): Kestrel's own
 * requests say things and ask their questions, which a pause never withdraws. "Continue the task?" is not among them: only
 * `ConversationOwner.askContinue` asks it, with the number of the machine's ask (plan 7G).
 */
interface Dialogue {
    suspend fun say(text: String)

    /**
     * Asks [text] of [kind], spoken as [spoken], with a pick's [choices], which its card shows as buttons, and its [highest]
     * number, which its card's keypad keeps to (design 10.3; 0 for no range).
     */
    suspend fun question(text: String, kind: RequestQuestion, spoken: String = text, choices: List<String> = emptyList(), highest: Int = 0): ChannelAnswer
}

/**
 * The kinds of question that Kestrel's own requests ask through [Dialogue.question]: the switch to a past conversation,
 * "Delete the history?" and the update's download on a network that counts its data (D57). It has no member for "Continue the task?", so that the compiler keeps that question to
 * `ConversationOwner.askContinue`, the one way to ask it with its ask's number (plan 7G).
 */
enum class RequestQuestion(val kind: QuestionKind) {
    SWITCH(QuestionKind.SWITCH),
    DELETE_HISTORY(QuestionKind.DELETE_HISTORY),
    UPDATE(QuestionKind.YES_NO),
}

/** What [ConversationOwner] tells the engine about its dialogue, so that the machine knows what waits for the owner. */
sealed interface DialogueEvent {
    /**
     * Question [number] of [kind] is asked; [ask] is the number of the machine's ask of "Continue the task?" that the
     * question belongs to (`AskContinueGoal`, plan 7G), and null for every other question.
     */
    data class Asked(val number: Int, val kind: QuestionKind, val ask: Int? = null) : DialogueEvent

    /**
     * Question [number] closed: with the owner's [answer], or with none (null) when it was withdrawn, cancelled or failed;
     * for the open "Continue the task?" of the ask that runs, none is silence (plan 7G). [tap] is
     * the number of the owner's tap among his inputs when a card gave the answer, and null when an input gave it, which
     * reached the engine as its own event, or when nothing did (plan 7G): every answer reaches the engine with its source.
     */
    data class Answered(val number: Int, val answer: ChannelAnswer? = null, val tap: Long? = null) : DialogueEvent

    data class HandedOver(val number: Int) : DialogueEvent

    /** The goal waits, for at most [millis] from now (main spec 11.7); a second one of the same [number] is the same wait after a change of the phone's clock. */
    data class Waits(val number: Int, val words: String, val millis: Long, val waitsFor: WaitFor = WaitFor.TIME) : DialogueEvent {
        override fun toString(): String = "Waits(number=$number, words=${words.length} chars, millis=$millis, waitsFor=$waitsFor)"
    }

    /** What wait [number] waits for came before its time. */
    data class WaitCame(val number: Int) : DialogueEvent

    /** Wait [number] is over, and what Kestrel says about it has been said: the goal acts again, and [leavesPhone] says whether the owner keeps his phone meanwhile. */
    data class WaitDone(val number: Int, val leavesPhone: Boolean = false) : DialogueEvent

    /** The goal took the phone back that a wait's end had left with the owner. */
    data object PhoneTaken : DialogueEvent

    /**
     * Hand-over [number] ended. [act] is the number of the owner's tap among his inputs when a card's Continue or Cancel
     * ended it, and null when an input ended it, which reached the engine as its own event, or when it ended by itself
     * (plan 7G): every act that ends a hand-over reaches the engine with its number, as a question's answer does.
     */
    data class HandOverDone(val number: Int, val act: Long? = null) : DialogueEvent
}
