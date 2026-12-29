package dev.kestrel.app.conversation

import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.listen.VoicePath
import dev.kestrel.conversation.channel.AnswerGate
import dev.kestrel.conversation.channel.AnswerWay
import dev.kestrel.conversation.channel.CardAnswer
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.ChannelQuestion
import dev.kestrel.conversation.channel.HandOverAnswer
import dev.kestrel.conversation.channel.HandOverPart
import dev.kestrel.conversation.channel.OutputSlot
import dev.kestrel.conversation.channel.OwnerChannel
import dev.kestrel.conversation.channel.QuestionEnding
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.TaskOutcome
import dev.kestrel.safety.HandOver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The conversation's voice (design 11 of sub-project 7): it speaks and shows through the Orchestrator ([voice]), which
 * decides every word that Kestrel speaks and runs the answer waits, and it takes Android's parts from [screen], [audio],
 * [handOvers] and [permissions]. A question is spoken whenever a voice session's engines have all loaded, and again
 * once they have after Kestrel was off; its spoken answer reaches the conversation as an input, so [ask] returns only a
 * card's answer: a guarded question's ([AnswerGate.guarded]), which shows while Kestrel speaks, so that the question keeps a
 * way to answer it when no spoken answer counts. Before Kestrel speaks a guarded question, as its own or as the spoken copy
 * of a typed conversation's, one guard ([guard]) looks for another app's audio and pauses it, and says [AUDIO_PAUSED] first;
 * only a guard that passed clears the question for a spoken answer ([VoicePath.cleared]; spec 12.4). What Kestrel says
 * unasked, a typed conversation's words and a task's progress, it says only while [mayTalk] holds, read again after each wait
 * and right before each sentence plays (spec 8.4). How a task ended while the phone is locked is said only while [inHeadset]
 * holds: where only the owner hears it. The bar lets a question's or a hand-over's text go once it has ended.
 */
internal class VoiceChannel(
    private val voice: VoicePath,
    private val screen: OwnerScreen,
    private val cards: OwnerCards,
    private val audio: OtherAudio,
    private val handOvers: HandOverSignals,
    private val permissions: PermissionDialog,
    private val offVoice: OffVoice,
    private val mayTalk: () -> Boolean = { true },
    private val inHeadset: () -> Boolean = { false },
    private val audioSettleMillis: Long = AUDIO_SETTLE_MILLIS,
) : OwnerChannel {
    override val kind: InputChannel = InputChannel.VOICE

    // Spoken outputs take turns in the order in which they came: each starts once the one before it has ended, so that a
    // sentence that the engine says at once, as "I got 'X' too late", never plays over a goal's final words. Whatever
    // stops Kestrel's speech, as the owner's stop does (decision 10), also keeps the outputs that came before it unspoken,
    // also those that wait for their turn here or in the engine: each output takes both voices' marks when the engine
    // emits it (`take`), and the voice that speaks it judges it by its mark when its turn comes (one rule for both voices,
    // plan 7F). The voice session's mark is the output's arrival, which the Orchestrator learns in its own order
    // (`VoicePath.came`); Kestrel's own voice's is the count of its stops (`OffVoice.stops`), which counts every stop of
    // Kestrel's speech: the owner's ([stopSpeech]) and each one of the Orchestrator's (`VoicePath.onSpeechStopped`), as the
    // wake word's. Turning Kestrel on or off is a switch of voice, never a stop: it drops nothing that waits, and which
    // voice speaks a typed conversation's words is decided at their turn (`VoicePath.kestrelOn`); turning on ends what
    // Kestrel's own voice speaks (`VoicePath.onKestrelOn`), so that only one voice speaks.
    private val speaking = Mutex()

    init {
        voice.onSpeechStopped(offVoice::stop)
        voice.onKestrelOn(offVoice::endSpeech)
    }

    // The marks of both voices when an output was emitted: the voice session's arrival and Kestrel's own voice's stops.
    private class Marks(val arrival: Long, val ownStops: Long)

    override suspend fun show(output: ChannelOutput) = take().show(output)

    override fun take(): OutputSlot {
        val marks = Marks(voice.came(), offVoice.stops)
        return OutputSlot { output -> shown(output, marks) }
    }

    // Speech reads the output in its form for the ear (spec 8.4), and a text that is only shown as its words (spec 22.2.5).
    private suspend fun shown(output: ChannelOutput, marks: Marks) {
        when (output) {
            is ChannelOutput.Said -> said(output, marks)
            // A spoken final reply's end opens the follow-up window (design 6.6 of sub-project 7).
            is ChannelOutput.Report -> inTurn {
                voice.say(output.aloud(AnswerWay.VOICE), marks.arrival, final = true, done = output.outcome == TaskOutcome.DONE)
            }
            is ChannelOutput.Shown -> voice.show(output.words)
            is ChannelOutput.EndedWhileLocked -> inTurn { endedWhileLocked(output, marks) }
        }
    }

    private suspend fun endedWhileLocked(output: ChannelOutput.EndedWhileLocked, marks: Marks) {
        if (!inHeadset()) return
        val own = offVoice.mark(marks.ownStops)
        if (output.typedCopy && !voice.kestrelOn && offVoice.speak(output.words, own, inHeadset)) return
        voice.say(output.words, marks.arrival, done = !output.typedCopy && output.outcome == TaskOutcome.DONE, may = inHeadset)
    }

    // Kestrel's own voice speaks only a typed conversation's words while Kestrel is off at their turn (design 10.6 and 11
    // of sub-project 7); all other words go to the voice session, whose Rules only show them while Kestrel is off. A
    // question's spoken copy ends with the question (plan 7F): the conversation cancels it once the owner answered on
    // another channel, and the question's withdrawal stops Kestrel's speech of it, while the other words go on. Kestrel's
    // own voice stops a cancelled reply itself.
    private suspend fun said(output: ChannelOutput.Said, marks: Marks) {
        try {
            inTurn {
                // The own voice's mark before the mode: a switch of voice between the two keeps the words from the own voice,
                // which then gives them back for the voice session.
                val own = offVoice.mark(marks.ownStops)
                // A question's copy names the ways of answering that work with the voice that speaks it (spec 12.4).
                val ownVoiceTook = output.typedCopy && !voice.kestrelOn && offVoice.speak(output.aloud(output.cardOnly ?: AnswerWay.CARD_OR_SPEAK), own)
                if (!ownVoiceTook) sessionSays(output, marks)
            }
        } catch (e: CancellationException) {
            output.question?.let(voice::withdraw)
            throw e
        }
    }

    // A typed conversation's words wait for a session's voice to load here and not in its player, so that the phone's silence
    // is read once the voice can play them.
    private suspend fun sessionSays(output: ChannelOutput.Said, marks: Marks) {
        if (output.typedCopy) {
            voice.phase.first { it != SessionPhase.LOADING }
            if (!mayTalk()) return
        }
        val may = if (output.typedCopy) mayTalk else ALWAYS
        val question = output.question
        val kind = output.questionKind
        if (question == null || kind == null || !voice.kestrelOn) {
            voice.say(output.aloud(AnswerWay.VOICE), marks.arrival, question = question, may = may)
            return
        }
        val guard = guard(question, kind, output.cardOnly)
        // The guard's wait can outlast the headset.
        if (!may()) return
        val leftOut = voice.say(guard.said(output.aloud(guard.way)), marks.arrival, question = question, may = may)
        // Then only the card answers (spec 12.4); the Rules say it of a question that the voice asks.
        if (leftOut && guard.way == AnswerWay.VOICE && AnswerGate.guarded(kind)) voice.say(QuestionEnding.PART_UNSAID, marks.arrival, question = question, may = may)
    }

    // Spec 8.9: progress is old by the time that another sentence has ended or a voice has loaded, so it is said only by a
    // voice that is loaded and free. The conversation cancels it once its task no longer acts, which ends it here at once.
    override suspend fun narrate(text: String, typed: Boolean) {
        val marks = Marks(voice.came(), offVoice.stops)
        if (!speaking.tryLock()) return
        try {
            currentCoroutineContext().ensureActive()
            if (!mayTalk()) return
            when {
                voice.kestrelOn -> if (voice.phase.value == SessionPhase.READY) voice.narrate(text, marks.arrival, mayTalk)
                typed -> offVoice.speakNow(text, offVoice.mark(marks.ownStops))
            }
        } finally {
            speaking.unlock()
        }
    }

    private suspend fun inTurn(speak: suspend () -> Unit) = speaking.withLock { speak() }

    /**
     * The owner's Stop, however it came: spoken, typed, on the screen or on the notification (plan 7F). The Orchestrator
     * stops the voice session's speech (`VoicePath.stopSpeaking`, its `Effect.StopSaying`), Kestrel's own voice stops the
     * words that it speaks, and the outputs that came before it, also those that wait for their turn, are not spoken.
     */
    fun stopSpeech() {
        voice.stopSpeaking()
        offVoice.stop()
    }

    // The card and speech take the question's words, without the model's Markdown marks (spec 22.2.5), and literally for a
    // question whose yes authorizes exact words (spec 12.4; plan 8E).
    override suspend fun ask(question: ChannelQuestion): CardAnswer = try {
        val asked = question.words
        if (AnswerGate.guarded(asked.kind)) withCard(asked) else spoken(asked)
    } finally {
        // The voice's answer wait ends, and a withdrawn question still lets the bar go (D32 item 1 of sub-project 5).
        voice.withdraw(question.number)
        withContext(NonCancellable) { screen.releaseBar() }
    }

    // The voice's hand-over has no button: the owner's "Kestrel, continue" reaches the conversation as an input. The voice
    // is always the hand-over's own channel; only the text channel shows a copy of its card (plan 7F).
    override suspend fun handOver(handOver: HandOver, part: HandOverPart): HandOverAnswer = try {
        check(part == HandOverPart.OWN) { "The voice shows no hand-over's card" }
        voice.handOver(handOver.text)
        handOvers.opened(handOver.kind)
        handOvers.endedByItself(handOver.kind)
        HandOverAnswer(HandOverEnd.DONE_BY_ITSELF, act = null)
    } finally {
        withContext(NonCancellable) { screen.releaseBar() }
    }

    // Kestrel's own permission request is a hand-over of kind PERMISSION (design D12 and D15 of sub-project 5): it ends
    // when Android's dialog answers, or when the owner says "Kestrel, continue" first.
    override suspend fun askPermission(permissions: List<String>, why: String): PermissionEnd = try {
        voice.handOver(why)
        this.permissions.ask(permissions)
    } finally {
        withContext(NonCancellable) { screen.releaseBar() }
    }

    override suspend fun leaveKestrel(): Boolean = screen.awaitKestrelLeft()

    // The card and the spoken question together: the card's button answers here, the voice as an input (D32 item 18). The
    // card goes through the desk, which shares it with the text channel's copy of the question (design 10.3 of sub-project
    // 7); without a screen session there is no card, and only the voice answers. The voice's card has no Reply…, so the
    // desk gives it only answers.
    private suspend fun withCard(question: ChannelQuestion): CardAnswer = coroutineScope {
        val asking = launch { spoken(question) }
        val tapped = cards.ask(OwnerCard.of(question, reply = false))
        asking.cancel()
        CardAnswer(checkNotNull(tapped.choice.answer) { "The voice's card has no Reply…" }, tapped.act)
    }

    // Asks the question each time a voice session's engines have all loaded, from now on, until the conversation
    // withdraws it, each time after the guard, with the ending for the ways of answering that count (spec 12.4).
    private suspend fun spoken(question: ChannelQuestion): Nothing {
        voice.phase.map { it == SessionPhase.READY }.distinctUntilChanged().collectLatest { ready ->
            if (!ready) return@collectLatest
            val guard = guard(question.number, question.kind, question.cardOnly)
            voice.ask(question.number, guard.said(question.kind.aloud(question.spoken, guard.way)), question.kind)
        }
        awaitCancellation()
    }

    // How a spoken question is answered now ([way]), and whether Kestrel [paused] another app's audio for that.
    private class Guard(val way: AnswerWay, val paused: Boolean = false) {
        fun said(words: String): String = if (paused) "$AUDIO_PAUSED $words" else words
    }

    // The one guard of every question that the voice asks or speaks (design D32 item 17; spec 12.4): a guarded one is cleared
    // for a spoken answer when the voice says all of it ([cardOnly] is null) and no other app's audio plays, or after Kestrel
    // paused it.
    private suspend fun guard(question: Int, kind: QuestionKind, cardOnly: AnswerWay?): Guard {
        if (cardOnly != null) return Guard(cardOnly)
        if (!AnswerGate.guarded(kind)) return Guard(AnswerWay.VOICE)
        val paused = audio.playing()
        if (paused) {
            audio.pause()
            delay(audioSettleMillis)
            if (audio.playing()) return Guard(AnswerWay.CARD)
        }
        voice.cleared(question)
        return Guard(AnswerWay.VOICE, paused)
    }

    override fun toString(): String = "VoiceChannel"

    companion object {
        const val AUDIO_PAUSED = "I paused the other app's audio."

        /** How long Android takes to report a paused player as stopped. */
        const val AUDIO_SETTLE_MILLIS = 500L

        private val ALWAYS = { true }
    }
}
