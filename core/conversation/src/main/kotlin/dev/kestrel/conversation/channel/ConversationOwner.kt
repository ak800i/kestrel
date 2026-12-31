package dev.kestrel.conversation.channel

import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.agent.port.TimedWait
import dev.kestrel.agent.port.WaitEnd
import dev.kestrel.agent.port.WaitFor
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.model.AnswerSource
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.safety.Category
import dev.kestrel.safety.Confirmation
import dev.kestrel.safety.HandOver
import dev.kestrel.safety.HandOverKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * The owner as a goal and the conversation talk to him (design 5.3, 10.3 and 11 of sub-project 7): the parts that are
 * not Android, one question at a time, the waits and wakes, and the pause gate. The channels (`:app`'s `VoiceChannel`)
 * and `:app`'s `GoalOwner`, which decorates it for a goal's round, hold the Android parts.
 *
 * Kestrel's words go to the channel of the owner's latest input ([routing]); with "Speak replies to typed requests" on,
 * a typed conversation's words and questions are spoken too, and a typed final reply reaches the voice as words only,
 * so that it opens no follow-up window (design 11). A question goes to that channel, and in a spoken conversation
 * "Continue the task?" shows its card as well. While Kestrel is off ([kestrelOn] is false: its listening mode is `OFF`,
 * so the voice hears nothing and speaks only a typed conversation's words with the setting on, design 11), a spoken
 * conversation's words are only shown, and every question, hand-over and permission request also gets the text
 * channel's card (a permission request's is a hand-over's card, because Android's dialog is shown once), from the
 * moment Kestrel turns off; a card stays until what it shows has ended, also when Kestrel is on again, so that the
 * owner never loses a way to answer. The first answer wins, from a channel's card or from an input that the engine
 * hands over with [answer], and the others are withdrawn. [events] tells the engine when a question or a hand-over
 * opens and closes, and with which answer a question closed and, when a card gave the answer or ended the hand-over, the
 * number of the owner's tap (plan 7G), and it says when it has taken one ([heard]). A pause ([pause]) withdraws a goal's open question, whose answer is then `Interrupted`, and closes
 * the gate until [resume]; the conversation's own questions ([question]) are never withdrawn by it. [startWork] clears
 * what earlier work left: a pause that came after its round had ended, and a fresh look. After an answer that the owner
 * gave on Kestrel's own screen, whatever its kind, the gate returns `RESUMED` once, so that the run looks at the screen
 * afresh (design 10.3). A hand-over and a permission request that a pause meets wait for the resume before they take
 * their turn, so that the conversation can ask "Continue the task?" meanwhile; they end by the channel, or by the
 * engine's [endHandOver]; after "Kestrel, continue" a permission request asks [permissions] whether Android granted
 * them. A tap on the card of a hand-over or a permission request is the owner's act of its moment: [acted] gets its
 * number before the round goes on, so that the round's next screen turn names it, as it names the input of a spoken
 * "Kestrel, continue" (design 6.5; plan 7F).
 */
class ConversationOwner(
    private val channels: Map<InputChannel, OwnerChannel>,
    private val permissions: (List<String>) -> PermissionEnd,
    private val kestrelOn: StateFlow<Boolean>,
    private val routing: () -> Routing,
    private val acted: (Long) -> Unit = {},
    private val events: (DialogueEvent) -> Unit,
) : OwnerPort, Dialogue {
    /** The owner's latest input's channel, and whether typed replies are spoken too (design 11). */
    data class Routing(val channel: InputChannel, val speakTyped: Boolean)

    private class Waiting<T>(val number: Int, val goal: Boolean, val kind: QuestionKind? = null) {
        val done = CompletableDeferred<T>()

        /** Whether the voice asks it now ([askAloud]). */
        val aloud = MutableStateFlow(false)
    }

    /**
     * An answer as it arrived: [leftScreen] when the owner gave it on Kestrel's own screen, and [tap], the number of his tap
     * when a card gave it (plan 7F).
     */
    private class Given(val answer: ChannelAnswer, val leftScreen: Boolean, val tap: Long? = null)

    private class Draft(
        val text: String,
        val kind: QuestionKind,
        val spoken: String = text,
        val confirmation: Confirmation? = null,
        val choices: List<String> = emptyList(),
        val highest: Int = 0,
        val ask: Int? = null,
    )

    private val turns = Mutex()
    private val numbers = AtomicInteger()
    private val lock = Any()
    private var openQuestion: Waiting<Given>? = null
    private var openHandOver: Waiting<HandOverEnd>? = null
    private var openWait: Pair<Waiting<WaitEnd>, TimedWait>? = null
    private var pause: CompletableDeferred<Unit>? = null
    private var fresh = false
    private val unheard = mutableMapOf<DialogueEvent, CompletableDeferred<Unit>>()

    /** The open question's kind, for the hook `agent-state`. */
    @Volatile
    var asking: QuestionKind? = null
        private set

    /** The open confirmation's category, for the hook `agent-state`. */
    @Volatile
    var confirming: Category? = null
        private set

    /** The open hand-over's kind, for the hook `agent-state`. */
    @Volatile
    var handOverKind: HandOverKind? = null
        private set

    override suspend fun say(text: String) = take(ChannelOutput.Said(text)).show()

    /**
     * Takes [output] as the conversation emits it ([OwnerChannel.take]): its places on the channels, with their marks,
     * are this moment's, and the result shows it in its turn, routed as the mode is then, so that turning Kestrel on or
     * off, which is never a stop, sends the waiting words to the voice that fits (plan 7F). It says or shows the words
     * on the owner's latest channel, and speaks them too when a typed reply is spoken; while Kestrel is off, a spoken
     * conversation's words are only shown, so that no follow-up window opens (design 10.6 and 11). A task's end on the lock
     * screen goes only to the voice, where the owner's report would be spoken too.
     */
    fun take(output: ChannelOutput): TakenOutput {
        val slots = channels.mapValues { (_, channel) -> channel.take() }
        return TakenOutput { routed(output, slots) }
    }

    private suspend fun routed(output: ChannelOutput, slots: Map<InputChannel, OutputSlot>) {
        val route = routing()
        when {
            output is ChannelOutput.WhileLocked -> {
                val typed = route.channel == InputChannel.TEXT
                if (if (typed) route.speakTyped else kestrelOn.value) slots[InputChannel.VOICE]?.show(output.copy(typedCopy = typed))
            }
            route.channel == InputChannel.TEXT -> {
                slots[InputChannel.TEXT]?.show(output)
                if (route.speakTyped) slots[InputChannel.VOICE]?.show(spokenCopy(output))
            }
            kestrelOn.value -> slots[InputChannel.VOICE]?.show(output)
            else -> slots[InputChannel.VOICE]?.show(ChannelOutput.Shown(textOf(output)))
        }
    }

    override suspend fun question(text: String, kind: RequestQuestion, spoken: String, choices: List<String>, highest: Int): ChannelAnswer =
        dialogue(Draft(text, kind.kind, spoken, choices = choices, highest = highest), goal = false).answer

    /**
     * Asks "Continue the task?" for the machine's ask [ask] (plan 7G), whose number its `Asked` carries, so that only the
     * ask that runs opens the question. Its answer, with the number of the owner's tap on its card when a card gave it,
     * reaches the machine only as the dialogue's `Answered`, which resumes or ends the goal in that one step, so that the
     * round that a yes on its card resumes acts for the moment of the tap (design 6.5 of sub-project 7); it returns nothing.
     */
    suspend fun askContinue(ask: Int) {
        dialogue(Draft(ConversationTexts.CONTINUE_GOAL, QuestionKind.CONTINUE_GOAL, ask = ask), goal = false)
    }

    override suspend fun ask(question: String, kind: AnswerKind, choices: List<String>, highest: Int): Answer =
        answerOf(dialogue(Draft(question, kindOf(kind), choices = choices, highest = highest), goal = true).answer)

    override suspend fun confirm(confirmation: Confirmation): ConfirmEnd =
        when (dialogue(Draft(confirmation.question, QuestionKind.CONFIRM, confirmation.spoken, confirmation), goal = true).answer) {
            ChannelAnswer.Yes -> ConfirmEnd.YES
            ChannelAnswer.Silence -> ConfirmEnd.TIMEOUT
            ChannelAnswer.Interrupted -> ConfirmEnd.INTERRUPTED
            else -> ConfirmEnd.NO
        }

    override suspend fun handOver(handOver: HandOver): HandOverEnd {
        val answered = { answer: HandOverAnswer -> Ended(answer.end, answer.act) }
        return handedOver(handOver.kind, { answered(it.handOver(handOver)) }, { answered(it.handOver(handOver, HandOverPart.CARD)) }) { it }
    }

    // The wait has no channel of its own: the view shows it, and Kestrel's words about it are the run's.
    override suspend fun <T> whileWaiting(wait: TimedWait, block: suspend (Deferred<WaitEnd>) -> T): T = inTurnAfterPause {
        val waiting = Waiting<WaitEnd>(numbers.incrementAndGet(), goal = true)
        synchronized(lock) { openWait = waiting to wait }
        val began = DialogueEvent.Waits(waiting.number, wait.words, wait.left(), wait.waitsFor)
        val heard = CompletableDeferred<Unit>()
        var end: WaitEnd? = null
        val result = try {
            if (wait.waitsFor == WaitFor.SCREEN) {
                // Process earlier lock and call signals before the first screen read or display request.
                val registered = CompletableDeferred<Unit>()
                tell(began, registered)
                registered.await()
            } else {
                events(began)
            }
            coroutineScope {
                // The conversation ends the wait for what came, as for its time, since the task can't go on while he is away.
                val comes = launch {
                    wait.comes()
                    events(DialogueEvent.WaitCame(waiting.number))
                }
                waiting.done.invokeOnCompletion { comes.cancel() }
                block(waiting.done).also { end = waiting.done.await() }
            }
        } finally {
            synchronized(lock) { openWait = null }
            tell(DialogueEvent.WaitDone(waiting.number, end), heard)
        }
        heard.await()
        result
    }

    override suspend fun takePhone() {
        val heard = CompletableDeferred<Unit>()
        tell(DialogueEvent.PhoneTaken, heard)
        heard.await()
    }

    // The conversation hears of a lock or a call and of the goal in one order, so once it has heard [event] ([heard]), the gate
    // is closed for every one that came before.
    private fun tell(event: DialogueEvent, heard: CompletableDeferred<Unit>) {
        synchronized(lock) { unheard[event] = heard }
        events(event)
    }

    /** The conversation has taken [event], with everything that follows from it. */
    fun heard(event: DialogueEvent) {
        synchronized(lock) { unheard.remove(event) }?.complete(Unit)
    }

    // Android's dialog is shown once, by the owner's channel. The card that a spoken conversation gets once Kestrel is off
    // is a hand-over's card, whose Continue checks what Android granted, so the dialog never shows a second time.
    override suspend fun askPermission(permissions: List<String>, why: String): PermissionEnd {
        val ended = { end: HandOverEnd -> if (end == HandOverEnd.CONTINUED) this.permissions(permissions) else PermissionEnd.REFUSED }
        return handedOver(
            HandOverKind.PERMISSION,
            { Ended(it.askPermission(permissions, why), act = null) },
            { channel -> channel.handOver(HandOver.of(HandOverKind.PERMISSION), HandOverPart.CARD).let { Ended(ended(it.end), it.act) } },
            ended,
        )
    }

    override suspend fun gate(): Gate {
        val paused = synchronized(lock) { pause }
        if (paused != null) {
            paused.await()
            // The resume's fresh look is also the one that an answer on Kestrel's own screen left.
            synchronized(lock) { fresh = false }
            return Gate.RESUMED
        }
        return if (synchronized(lock) { fresh.also { fresh = false } }) Gate.RESUMED else Gate.GO
    }

    // With no channel for the owner's latest input, nothing can take Kestrel's own screen away.
    override suspend fun leaveKestrel(): Boolean = channels[routing().channel]?.leaveKestrel() ?: false

    /**
     * The owner's [answer] to question [number], from an input; an older question's answer changes nothing. [leftScreen] is
     * true when he gave it on Kestrel's own screen, which leaves before the goal looks again (design 10.3). Here every
     * answer of an input is accepted or refused, by [AnswerGate] and its [source] (spec 12.4); a refused one leaves the
     * question open. A card's own answer comes through [OwnerChannel.ask], and a button always counts.
     */
    fun answer(number: Int, answer: ChannelAnswer, leftScreen: Boolean = false, source: AnswerSource = AnswerSource.SPOKEN) {
        val open = synchronized(lock) { openQuestion?.takeIf { it.number == number } } ?: return
        if (open.kind != null && AnswerGate.accepts(open.kind, answer, source)) open.done.complete(Given(answer, leftScreen))
    }

    /**
     * Whether the voice asks question [number] (spec 12.4). With [aloud], as after "Speak" on its card, the voice says it again
     * with the ending for a spoken answer and waits for one, by the voice's own rules, once a voice session listens. Without,
     * as when the owner types his answer, the voice's asking is withdrawn, so that the end of its own wait never closes the
     * question. The card stays, or shows now in a spoken conversation, so that the question keeps a way to answer it.
     */
    fun askAloud(number: Int, aloud: Boolean) {
        synchronized(lock) { openQuestion?.takeIf { it.number == number } }?.aloud?.value = aloud
    }

    /** Says what the task is doing now on the voice, when it can say it at once ([OwnerChannel.narrate]). */
    suspend fun narrate(text: String) {
        channels[InputChannel.VOICE]?.narrate(text, typed = routing().channel == InputChannel.TEXT)
    }

    /** Ends hand-over [number] with [end]: "Kestrel, continue", "cancel" or its 3 minutes. */
    fun endHandOver(number: Int, end: HandOverEnd) {
        synchronized(lock) { openHandOver?.takeIf { it.number == number } }?.done?.complete(end)
    }

    /** Ends wait [number] with [end]; one that has ended keeps its first end. */
    fun endWait(number: Int, end: WaitEnd) {
        synchronized(lock) { openWait?.first?.takeIf { it.number == number } }?.done?.complete(end)
    }

    /** The phone's clock changed during wait [number]: how long it still lasts goes out anew. */
    fun retimeWait(number: Int) {
        val (waiting, wait) = synchronized(lock) { openWait?.takeIf { it.first.number == number } } ?: return
        events(DialogueEvent.Waits(waiting.number, wait.words, wait.left(), wait.waitsFor))
    }

    /** A lock or a call paused the goal: its open question is withdrawn, and the gate closes. */
    fun pause() {
        val open = synchronized(lock) {
            if (pause == null) pause = CompletableDeferred()
            openQuestion?.takeIf { it.goal }
        }
        open?.done?.complete(Given(ChannelAnswer.Interrupted, leftScreen = false))
    }

    /** The goal goes on: the gate opens and returns `RESUMED` to the waiting run. */
    fun resume() {
        synchronized(lock) { pause.also { pause = null } }?.complete(Unit)
    }

    /** A goal's round or Kestrel's own request starts: no pause and no fresh look of earlier work is left over. */
    fun startWork() {
        resume()
        synchronized(lock) { fresh = false }
    }

    private suspend fun dialogue(draft: Draft, goal: Boolean): Given = turns.withLock {
        val waiting = Waiting<Given>(numbers.incrementAndGet(), goal, draft.kind)
        synchronized(lock) {
            if (goal && pause != null) return@withLock Given(ChannelAnswer.Interrupted, leftScreen = false)
            openQuestion = waiting
        }
        val asked = ChannelQuestion(
            waiting.number,
            draft.text,
            draft.kind,
            draft.spoken,
            choices = draft.choices.take(OwnerPort.MAX_CHOICES),
            confirmation = draft.confirmation,
            highest = draft.highest,
        )
        asking = draft.kind
        confirming = draft.confirmation?.category
        events(DialogueEvent.Asked(waiting.number, draft.kind, draft.ask))
        var given: Given? = null
        try {
            race(asked, waiting.done, waiting.aloud).also {
                given = it
                if (it.leftScreen) synchronized(lock) { fresh = true }
            }
        } finally {
            synchronized(lock) { if (openQuestion === waiting) openQuestion = null }
            asking = null
            confirming = null
            events(DialogueEvent.Answered(waiting.number, given?.answer, given?.tap))
        }
    }

    // The question on the latest channel; in a spoken conversation its card too, at once for "Continue the task?" and for
    // any other question from the moment Kestrel is off or the owner types his answer; and its words spoken for a typed one
    // with the setting on. The voice asks it itself while [aloud] holds: from the start in a spoken conversation, and in a
    // typed one from the moment the owner wants to answer it aloud, in place of the spoken words. The first answer wins and the
    // others are withdrawn. A card shows over the app, so its answer leaves no screen of Kestrel's.
    private suspend fun race(asked: ChannelQuestion, answered: Deferred<Given>, aloud: MutableStateFlow<Boolean>): Given = coroutineScope {
        val route = routing()
        val byVoice = route.channel == InputChannel.VOICE
        val text = channels[InputChannel.TEXT]
        val voice = channels[InputChannel.VOICE]
        val askers = mutableListOf<Deferred<CardAnswer>>()
        aloud.value = byVoice
        if (text != null) {
            askers += async {
                if (byVoice && asked.kind != QuestionKind.CONTINUE_GOAL) combine(kestrelOn, aloud) { on, asks -> !on || !asks }.first { it }
                text.ask(asked)
            }
        }
        if (voice != null) {
            val copy = launch {
                val words = ChannelOutput.Said(asked.spoken, typedCopy = true, question = asked.number, questionKind = asked.kind, cardOnly = asked.cardOnly)
                if (!byVoice && route.speakTyped) voice.show(words)
            }
            askers += async { askedAloud(voice, asked, copy, aloud) }
        }
        select<Given> {
            answered.onAwait { it }
            for (asker in askers) asker.onAwait { Given(it.answer, leftScreen = false, tap = it.act) }
        }.also { currentCoroutineContext().cancelChildren() }
    }

    // The voice's asking while [aloud] holds, in place of its spoken [copy] of the question; each end of it withdraws the
    // question from the voice.
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun askedAloud(voice: OwnerChannel, asked: ChannelQuestion, copy: Job, aloud: StateFlow<Boolean>): CardAnswer =
        aloud.transformLatest { asks ->
            if (asks) {
                copy.cancelAndJoin()
                emit(voice.ask(asked))
            }
        }.first()

    /** How a hand-over or a permission request ended: its [value], and the number of the owner's tap that ended it ([act]). */
    private class Ended<T>(val value: T, val act: Long?)

    // The tap's number reaches the round before the hand-over returns to it, so that the round's next screen turn names it
    // (plan 7F).
    private suspend fun <T> handedOver(
        kind: HandOverKind,
        itself: suspend (OwnerChannel) -> Ended<T>,
        card: suspend (OwnerChannel) -> Ended<T>,
        ended: (HandOverEnd) -> T,
    ): T {
        val result = handedOverInTurn(kind, itself, card, ended)
        result.act?.let(acted)
        return result.value
    }

    private suspend fun <T> handedOverInTurn(
        kind: HandOverKind,
        itself: suspend (OwnerChannel) -> Ended<T>,
        card: suspend (OwnerChannel) -> Ended<T>,
        ended: (HandOverEnd) -> T,
    ): Ended<T> = inTurnAfterPause {
        val waiting = Waiting<HandOverEnd>(numbers.incrementAndGet(), goal = true)
        synchronized(lock) { openHandOver = waiting }
        handOverKind = kind
        events(DialogueEvent.HandedOver(waiting.number))
        var result: Ended<T>? = null
        try {
            coroutineScope {
                val route = routing()
                val own = channels[route.channel]?.let { channel -> async { itself(channel) } }
                // A spoken conversation's hand-over gets its card with Continue and Cancel once Kestrel is off (design 10.3).
                val card = channels[InputChannel.TEXT]?.takeIf { route.channel == InputChannel.VOICE }?.let { text ->
                    async {
                        kestrelOn.first { on -> !on }
                        card(text)
                    }
                }
                // The engine's end comes for an input, which named the round's act itself (`EndHandOver`), or by itself.
                select<Ended<T>> {
                    waiting.done.onAwait { Ended(ended(it), act = null) }
                    if (own != null) own.onAwait { it }
                    if (card != null) card.onAwait { it }
                }.also { currentCoroutineContext().cancelChildren() }
            }.also { result = it }
        } finally {
            synchronized(lock) { if (openHandOver === waiting) openHandOver = null }
            handOverKind = null
            events(DialogueEvent.HandOverDone(waiting.number, result?.act))
        }
    }

    // A hand-over that a pause met before it began begins after the resume, as today (design D2 of sub-project 5). It waits
    // for the resume before it takes its turn, so that the conversation can ask "Continue the task?" meanwhile, and looks
    // again once it has the turn, because a pause may have come while it waited for the turn.
    private suspend fun <T> inTurnAfterPause(block: suspend () -> T): T {
        while (true) {
            synchronized(lock) { pause }?.await()
            turns.lock()
            if (synchronized(lock) { pause } == null) break
            turns.unlock()
        }
        try {
            return block()
        } finally {
            turns.unlock()
        }
    }

    // The voice's copy of a typed conversation's output: a final reply becomes words, because the owner typed (design 11),
    // which the voice speaks with the voice that fits when their turn comes (plan 7F).
    private fun spokenCopy(output: ChannelOutput): ChannelOutput = when (output) {
        is ChannelOutput.Shown -> output
        else -> ChannelOutput.Said(textOf(output), typedCopy = true)
    }

    private fun textOf(output: ChannelOutput): String = when (output) {
        is ChannelOutput.Said -> output.text
        is ChannelOutput.Shown -> output.text
        is ChannelOutput.Report -> output.text
        is ChannelOutput.WhileLocked -> ConversationTexts.whileLocked(output.outcome)
    }

    override fun toString(): String = "ConversationOwner(asking=$asking, handOver=$handOverKind)"

    companion object {
        /** The card's and the transcript's kind of the agent's question. */
        fun kindOf(kind: AnswerKind): QuestionKind = when (kind) {
            AnswerKind.YES_NO -> QuestionKind.YES_NO
            AnswerKind.FREE -> QuestionKind.FREE
            AnswerKind.PICK_NUMBER -> QuestionKind.PICK
            AnswerKind.SCREENSHOT -> QuestionKind.SCREENSHOT
            AnswerKind.LIMIT -> QuestionKind.LIMIT
            AnswerKind.MEMORY -> QuestionKind.MEMORY
            AnswerKind.MEMORY_FINAL -> QuestionKind.MEMORY_FINAL
        }

        /** The agent's answer for the owner's: his words, a number, yes, no, silence or an interruption. */
        fun answerOf(answer: ChannelAnswer): Answer = when (answer) {
            ChannelAnswer.Yes -> Answer.Yes
            ChannelAnswer.No -> Answer.No
            is ChannelAnswer.Text -> Answer.Text(answer.text)
            is ChannelAnswer.Pick -> Answer.Number(answer.number)
            ChannelAnswer.Always -> Answer.Always
            ChannelAnswer.Silence -> Answer.Silence
            ChannelAnswer.Interrupted -> Answer.Interrupted
        }
    }
}
