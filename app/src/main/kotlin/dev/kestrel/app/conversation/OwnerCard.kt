package dev.kestrel.app.conversation

import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.app.R
import dev.kestrel.app.listen.OfferTexts
import dev.kestrel.conversation.channel.AnswerGate
import dev.kestrel.conversation.channel.ChannelQuestion
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.ChannelAnswer

/**
 * A choice on Kestrel's card (design 10.3 of sub-project 7): one of its buttons ([CardButton]), or a touch elsewhere
 * ([Elsewhere]), which is no button. [answer] is the answer that it gives ("Reply…" and "Edit…" give none, because they
 * open the field for the owner's words, [opensField], nor does "Speak").
 */
internal sealed interface CardChoice {
    val answer: ChannelAnswer?

    /** Whether the button opens the conversation's field for the owner's words, as "Reply…" and "Edit…" do (plan 8E). */
    val opensField: Boolean get() = false

    data object Yes : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.Yes
        override val label: Int = R.string.card_yes
    }

    data object No : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.No
        override val label: Int = R.string.card_no
    }

    /** The screenshot question's permanent yes, which only this button gives (spec 12.4). */
    data object Always : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.Always
        override val label: Int = R.string.card_always
    }

    data object Confirm : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.Yes
        override val label: Int = R.string.card_confirm
    }

    data object Cancel : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.No
        override val label: Int = R.string.card_cancel
    }

    data object Continue : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.Yes
        override val label: Int = R.string.card_continue
    }

    data object Stop : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.No
        override val label: Int = R.string.card_stop
    }

    data object Reply : CardWord {
        override val answer: ChannelAnswer? = null
        override val label: Int = R.string.card_reply
        override val opensField: Boolean get() = true
    }

    /** A memory question's "Edit…" (plan 8E): "Reply…" under its own word, whose typed entry Kestrel checks and asks about again. */
    data object Edit : CardWord {
        override val answer: ChannelAnswer? = null
        override val label: Int = R.string.card_edit
        override val opensField: Boolean get() = true
    }

    /**
     * "Speak" (spec 12.4): Kestrel starts to listen, if it does not, and asks the question aloud for a spoken answer; the
     * card stays. It is no answer itself.
     */
    data object Speak : CardWord {
        override val answer: ChannelAnswer? = null
        override val label: Int = R.string.card_speak
    }

    /** The "Ask Kestrel?" offer's Ask (design spec, section 22.7.2). */
    data object Ask : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.Yes
        override val label: Int = R.string.card_ask
    }

    /** The "Ask Kestrel?" offer's Dismiss. */
    data object Dismiss : CardWord {
        override val answer: ChannelAnswer = ChannelAnswer.No
        override val label: Int = R.string.card_dismiss
    }

    /** A pick's choice number [number], from 1, or the number that the owner entered on the card's keypad. */
    data class Pick(val number: Int) : CardButton {
        override val answer: ChannelAnswer get() = ChannelAnswer.Pick(number)
    }

    /**
     * A touch anywhere but on the card, which answers only a card that [OwnerCard.endsOnTouchElsewhere] (section 22.7.2).
     * It is no [CardButton], so no card can list it among its buttons, and it has no answer of its own.
     */
    data object Elsewhere : CardChoice {
        override val answer: ChannelAnswer? = null
    }
}

/** A button of Kestrel's card: a [CardWord], or a pick's [CardChoice.Pick], whose button says its choice. */
internal sealed interface CardButton : CardChoice

/** A button that says a word, the string [label]. */
internal sealed interface CardWord : CardButton {
    val label: Int
}

/**
 * A card that Kestrel shows the owner (design 10.3 of sub-project 7): [key] names it, the conversation's question number
 * or, for Kestrel's own cards (a hand-over's and an "Ask Kestrel?" offer's), a negative key of [OwnCardKeys]; [text] says
 * it; [choices] are its buttons, in order; [picks] are a pick's choices, which its Pick buttons say; [question] is the
 * question's number and [kind] its kind, both null for Kestrel's own cards; [numberPad] puts the keypad on a pick that
 * carries no choices, which gives a number from 1 to [highest] (0: any number). With [endsOnTouchElsewhere], a touch
 * outside the card answers it ([CardChoice.Elsewhere]). toString prints no words.
 */
internal data class OwnerCard(
    val key: Int,
    val text: String,
    val choices: List<CardButton>,
    val picks: List<String> = emptyList(),
    val question: Int? = null,
    val kind: QuestionKind? = null,
    val numberPad: Boolean = false,
    val highest: Int = 0,
    val endsOnTouchElsewhere: Boolean = false,
) {
    init {
        require(choices.isNotEmpty()) { "A card has at least one button" }
    }

    /** Whether [choice] answers this card: one of its buttons, or a number of its keypad's range (review N1 of plan 7F). */
    fun takes(choice: CardChoice): Boolean =
        choice in choices || (numberPad && choice is CardChoice.Pick && choice.number >= 1 && (highest == 0 || choice.number <= highest)) ||
            (endsOnTouchElsewhere && choice == CardChoice.Elsewhere)

    /**
     * Whether the conversation screen's copy of the card answers it (plan 7F). A confirmation acts on the app at once, so
     * only the card over that app answers it (design 12.2 and 12.3); a hand-over is the owner's step in the app; and a pick
     * names a number on the app's screen, which Kestrel's screen would cover.
     */
    val answersOnScreen: Boolean get() = kind != null && kind != QuestionKind.CONFIRM && kind != QuestionKind.PICK

    /** Whether the conversation screen's microphone takes the answer to this card, instead of a new command. */
    val answersAloud: Boolean get() = answersOnScreen && CardChoice.Speak in choices

    override fun toString(): String =
        "OwnerCard(key=$key, text=${text.length} chars, choices=$choices, picks=${picks.size}, question=$question, kind=$kind, numberPad=$numberPad, highest=$highest, elsewhere=$endsOnTouchElsewhere)"

    companion object {
        /**
         * [question]'s card with its kind's buttons (design 10.3): "Reply…" when [reply] and the kind takes the owner's
         * words, never for a confirmation, which is always a button; a memory question's "Edit…" likewise, but never in its
         * last round ([QuestionKind.MEMORY_FINAL]; plan 8E). The text channel's cards ([reply]) have "Reply…", and "Speak" for
         * every kind (spec 12.4); the voice channel's (a guarded question's, [AnswerGate]) have neither. A pick shows its choices, at most
         * `OwnerPort.MAX_CHOICES`, or a keypad when it has none, and Cancel; its number is entered on the card, never on
         * Kestrel's screen, which would cover the app's numbers. A button that resumes a goal comes last, as on the goal
         * notification (plan 7E).
         */
        fun of(question: ChannelQuestion, reply: Boolean): OwnerCard {
            val words = listOfNotNull(CardChoice.Reply.takeIf { reply })
            val speak = listOfNotNull(CardChoice.Speak.takeIf { reply })
            val picks = question.choices.take(OwnerPort.MAX_CHOICES).takeIf { question.kind == QuestionKind.PICK }.orEmpty()
            val choices = when (question.kind) {
                QuestionKind.YES_NO -> listOf(CardChoice.Yes, CardChoice.No) + words + speak
                QuestionKind.SCREENSHOT -> listOf(CardChoice.Yes, CardChoice.Always, CardChoice.No) + words + speak
                QuestionKind.MEMORY -> listOf(CardChoice.Yes, CardChoice.No) + listOfNotNull(CardChoice.Edit.takeIf { reply }) + speak
                QuestionKind.MEMORY_FINAL -> listOf(CardChoice.Yes, CardChoice.No) + speak
                QuestionKind.CONFIRM -> listOf(CardChoice.Confirm, CardChoice.Cancel) + speak
                QuestionKind.PICK -> picks.indices.map { CardChoice.Pick(it + 1) } + speak + CardChoice.Cancel
                QuestionKind.FREE -> words + speak + CardChoice.Cancel
                QuestionKind.CONTINUE_GOAL, QuestionKind.LIMIT -> speak + listOf(CardChoice.Stop, CardChoice.Continue)
                QuestionKind.SWITCH, QuestionKind.DELETE_HISTORY -> listOf(CardChoice.Yes, CardChoice.No) + speak
            }
            val numberPad = question.kind == QuestionKind.PICK && picks.isEmpty()
            return OwnerCard(question.number, question.text, choices, picks, question.number, question.kind, numberPad, question.highest.takeIf { numberPad } ?: 0)
        }

        /** A hand-over's card (design 10.3): its sentence, Cancel and Continue. */
        fun handOver(key: Int, text: String): OwnerCard = OwnerCard(key, text, listOf(CardChoice.Cancel, CardChoice.Continue))

        /**
         * The "Ask Kestrel?" offer's card (design spec, section 22.7.2): the phrase as the recogniser wrote it, Dismiss and
         * Ask, the button that asks last; a touch elsewhere ends it. [key] is one of Kestrel's own cards' ([OwnCardKeys]).
         */
        fun offer(key: Int, phrase: String): OwnerCard =
            OwnerCard(key, OfferTexts.question(phrase), listOf(CardChoice.Dismiss, CardChoice.Ask), endsOnTouchElsewhere = true)
    }
}
