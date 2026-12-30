package dev.kestrel.app.conversation

import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.app.listen.CalledNames
import dev.kestrel.app.listen.OwnedBar
import dev.kestrel.conversation.channel.CardAnswer
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.ChannelQuestion
import dev.kestrel.conversation.channel.HandOverAnswer
import dev.kestrel.conversation.channel.HandOverPart
import dev.kestrel.conversation.channel.OwnerChannel
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.AnswerSource
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.safety.HandOver
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.selects.select

/** What the text channel needs of the conversation (design 10.1 of sub-project 7); the app graph gives the engine's. */
internal interface TypedConversation {
    /** The conversation's view now, whose open question typed words answer. */
    fun view(): ConversationView

    fun submit(input: OwnerInput)

    /** The owner tapped "Reply…" on question [question]'s card (design 10.3). */
    fun replyOpened(question: Int)

    /** The owner tapped "Speak" on question [question]'s card: Kestrel listens for his answer (spec 12.4). */
    fun answerAloud(question: Int)

    /** The screen's field holds words while the screen is in front (design 6.2). */
    fun composing(active: Boolean)
}

/**
 * An input that the owner's typing or the screen's buttons gave the conversation, with the conversation's view just
 * before the conversation got it ([before]), which the input cannot have changed yet: the screen arms its act against
 * that view, whichever of the input and the newer view reaches the screen first (the whole-plan review's M3 of plan
 * 7F). toString prints the intent's kind, never its words.
 */
internal data class SentInput(val intent: InputIntent, val before: ConversationView) {
    override fun toString(): String = "SentInput(${intent.javaClass.simpleName}, command=${before.command})"
}

/** Opens the conversation screen with question [question] in focus and the keyboard up ("Reply…", design 10.3). */
internal fun interface ReplyScreen {
    fun open(question: Int)
}

/**
 * The conversation's text channel (design 10, 11 and 12.2 of sub-project 7). Kestrel's words and final replies go to
 * the bar ([bar]), and the transcript draws them from the records; nothing is spoken here. Every question and hand-over
 * asks through the card desk ([cards]), which shares the card with the voice's copy of the question. "Reply…" on the
 * overlay holds the question for 5 minutes and opens the conversation screen with the question in focus; the typed
 * answer then reaches the conversation as an input, which withdraws the question.
 *
 * The owner's typed words and the screen's buttons become inputs only here: [read] reads typed words against the open
 * question, [input] makes the screen's own inputs (Stop, Continue, New conversation, a past conversation's Continue),
 * [choose] makes a button of the screen's copy of a card the owner's answer, and [submit] gives each to the
 * conversation and to [sent], from which the screen learns that the owner acted on it, with the view before the input.
 * The debug hook `conversation-type` types through [read] and [submit] too.
 */
internal class TextChannel(
    private val bar: OwnedBar,
    private val screen: OwnerScreen,
    private val cards: SharedCards,
    private val handOvers: HandOverSignals,
    private val permissions: PermissionDialog,
    private val replies: ReplyScreen,
    private val conversation: TypedConversation,
    private val names: () -> CalledNames = { CalledNames() },
    private val clock: () -> Long = System::currentTimeMillis,
) : OwnerChannel {
    override val kind: InputChannel = InputChannel.TEXT

    private val sentInputs = MutableSharedFlow<SentInput>(extraBufferCapacity = SENT_BUFFER)

    /**
     * Every input that the owner's typing or the screen's buttons gave the conversation, in order, with the view before
     * it.
     */
    val sent: SharedFlow<SentInput> = sentInputs.asSharedFlow()

    /**
     * The owner tapped [choice] on the screen's copy of the open card [key] (design 10.3): its answer reaches the
     * conversation as his input, so that the goal looks afresh; "Reply…" holds the question while he types, and "Speak" makes
     * Kestrel ask it aloud. A card that
     * only the overlay answers (a confirmation, a hand-over or a pick), a card that is no longer open, and a choice that the
     * card does not have take nothing, and no tap is kept for a later card (design 12.2).
     */
    fun choose(key: Int, choice: CardChoice) {
        val card = taking(key, choice) ?: return
        val question = checkNotNull(card.question)
        when {
            choice.opensField -> conversation.replyOpened(question)
            choice == CardChoice.Speak -> conversation.answerAloud(question)
            else -> submit(answerOf(card, choice))
        }
    }

    /**
     * The input that the owner's tap on [choice] of the screen's copy of the open card [key] gives, as [choose] submits it;
     * null when the card does not take it, or for "Reply…" and "Speak", which give none. The debug hook agent-answer notes it as the
     * hooks' before it submits it.
     */
    fun answer(key: Int, choice: CardChoice): OwnerInput? =
        taking(key, choice)?.takeIf { choice.answer != null }?.let { answerOf(it, choice) }

    private fun taking(key: Int, choice: CardChoice): OwnerCard? =
        cards.open.value?.takeIf { it.key == key && it.answersOnScreen && choice in it.choices }

    // The answer names its question, so that a tap that comes late answers no later one (Task A2).
    private fun answerOf(card: OwnerCard, choice: CardChoice): OwnerInput =
        input(InputIntent.Answer(checkNotNull(choice.answer), question = card.question, source = AnswerSource.CARD))

    /** The owner's typed [text] as an input, read against the open question (design 12.2); null for a text without words. */
    fun read(text: String): OwnerInput? = TypedInputs.read(text, conversation.view(), names())?.let(::input)

    /** An input of the conversation screen's own, such as its Stop or its Continue. */
    fun input(intent: InputIntent): OwnerInput = OwnerInput(InputIds.next(), InputChannel.TEXT, intent, clock())

    /**
     * Gives [input] to the conversation and tells [sent], with the conversation's view from before the conversation got
     * it.
     */
    fun submit(input: OwnerInput) {
        val before = conversation.view()
        conversation.submit(input)
        sentInputs.tryEmit(SentInput(input.intent, before))
    }

    fun composing(active: Boolean) = conversation.composing(active)

    override suspend fun show(output: ChannelOutput) {
        // The bar draws plain text: the model's Markdown without its marks (spec 22.2.5).
        bar.show(output.words)
    }

    // The desk returns only a button that answers, with the number of the owner's tap; "Reply…" and "Edit…" open the screen
    // for the owner's words, which come as an input. The card shows the question's words, without the model's Markdown
    // marks (spec 22.2.5), and a memory question's literally (plan 8E).
    override suspend fun ask(question: ChannelQuestion): CardAnswer {
        val tapped = cards.ask(OwnerCard.of(question.words, reply = true), onSpeak = { conversation.answerAloud(question.number) }) {
            conversation.replyOpened(question.number)
            replies.open(question.number)
        }
        return CardAnswer(checkNotNull(tapped.choice.answer) { "Reply… and Speak are no answers" }, tapped.act)
    }

    // A tap on the card's Continue or Cancel carries the number that the desk took at the tap, so that the round that goes on
    // names the owner's act of that moment (plan 7F). As the hand-over's own channel, the text channel opens what the
    // hand-over opens and watches for its end by itself; as the copy of a spoken conversation's hand-over, it shows only the
    // card, because the voice owns that hand-over, so that its page opens once (plan 7F).
    override suspend fun handOver(handOver: HandOver, part: HandOverPart): HandOverAnswer = coroutineScope {
        val card = OwnerCard.handOver(OwnCardKeys.next(), handOver.text)
        val tapped = async {
            val tap = cards.ask(card)
            HandOverAnswer(if (tap.choice == CardChoice.Continue) HandOverEnd.CONTINUED else HandOverEnd.CANCELLED, tap.act)
        }
        if (part == HandOverPart.CARD) return@coroutineScope tapped.await()
        handOvers.opened(handOver.kind)
        val byItself = async {
            handOvers.endedByItself(handOver.kind)
            HandOverAnswer(HandOverEnd.DONE_BY_ITSELF, act = null)
        }
        select<HandOverAnswer> {
            byItself.onAwait { it }
            tapped.onAwait { it }
        }.also { currentCoroutineContext().cancelChildren() }
    }

    // Design 10.6: a typed conversation's permission request says why on the bar and shows Android's dialog, once.
    override suspend fun askPermission(permissions: List<String>, why: String): PermissionEnd {
        bar.show(why)
        return this.permissions.ask(permissions)
    }

    override suspend fun leaveKestrel(): Boolean = screen.awaitKestrelLeft()

    override fun toString(): String = "TextChannel($cards)"

    private companion object {
        const val SENT_BUFFER = 16
    }
}
