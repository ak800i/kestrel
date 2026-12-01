package dev.kestrel.app.orchestrator

import dev.kestrel.commands.Command
import dev.kestrel.commands.InstantRouting
import dev.kestrel.commands.TaskPhrase
import dev.kestrel.conversation.model.InputIntent

/**
 * How the offer's rules give the owner's [intent] to the conversation: [Rules]' one way, with the transcript that gave it
 * ([heard], null for the card) and the effects that come [first].
 */
internal typealias Converse = (state: State, intent: InputIntent, heard: Event.Heard?, first: List<Effect>) -> Step

/**
 * The "Ask Kestrel?" offer's own rules (design spec, sections 22.7.2 and 22.7.3), which [Rules] calls, and the only place
 * that decides whether an offer stands: the exclusions, read from the state that the rules hold and from what has the
 * focus; the offer's show, its words on the bar, the answers to it and the reports of its card and its timers; and its
 * end with its note and, unless the owner accepted it or Kestrel is off, the 10 s pause.
 */
internal object OfferRules {
    /** How long an offer stands from the moment that it shows, as a fixed constant (section 22.7.2). */
    const val MILLIS = 8_000L

    /** How long an offer that ended without an acceptance holds the next one back (section 22.7.2). */
    const val PAUSE_MILLIS = 10_000L

    /**
     * The first exclusion that holds in [state] with [focus], or null when an offer may stand. A standing offer
     * ([Work.OFFERING]) is no work that excludes itself. A [focus] that could not be read (null) excludes the offer, because
     * a sensitive field, dictation or an agent-free app may have the focus.
     */
    fun exclusion(state: State, focus: InputFocus?): OfferExclusion? = when {
        !state.offerToAsk -> OfferExclusion.SWITCHED_OFF
        state.inCall -> OfferExclusion.CALL
        state.mode != Mode.LISTENING -> OfferExclusion.NOT_LISTENING
        !state.screenOn -> OfferExclusion.SCREEN_OFF
        state.micBusy -> OfferExclusion.MICROPHONE_BLOCKED
        state.goal != null -> OfferExclusion.GOAL_OPEN
        (state.work != Work.IDLE && state.work != Work.OFFERING) || state.asking || state.openQuestion != null ||
            state.conversation.ownRequest -> OfferExclusion.BUSY
        state.offerPause != null -> OfferExclusion.PAUSE
        focus == null -> OfferExclusion.FOCUS_UNKNOWN
        focus.privateInput != null -> OfferExclusion.SENSITIVE_FIELD
        focus.dictating -> OfferExclusion.DICTATING
        focus.typing -> OfferExclusion.TYPING
        focus.front != null && state.agentFree.isAgentFree(focus.front) -> OfferExclusion.AGENT_FREE
        else -> null
    }

    /**
     * Shows the offer of [phrase] at [now]: its deadline is [now] + [MILLIS]; its card, its words on the bar with the whole
     * time left, and its timer to the deadline. It counts as shown once Listening reports that it shows
     * ([OfferEvent.Shown]).
     */
    fun show(state: State, phrase: TaskPhrase, now: Long): Step {
        val offer = Offer(state.offers + 1, phrase, deadline = now + MILLIS)
        return Step(
            state.copy(work = Work.OFFERING, offers = offer.number, offer = offer),
            listOf(OfferEffect.ShowCard(offer), Effect.Show(Feedback.Offer(offer, MILLIS, OfferBar.ASK)), OfferEffect.TimeDeadline(offer.deadline)),
        )
    }

    /**
     * Whether the transcript of an utterance that the owner started at [spokeAt] is read as after the name: the owner said
     * "Kestrel" on its own while the offer stood, and the utterance may still answer it (section 22.7.2).
     */
    fun readsAfterName(state: State, spokeAt: Long?): Boolean {
        val offer = state.offer ?: return false
        return state.work == Work.OFFERING && offer.named && offer.answeredBy(spokeAt)
    }

    /**
     * A transcript while the offer stands (section 22.7.2), which Requests read as [request]; [shown] shows it on the bar.
     * Only an utterance that started once the offer showed and before its deadline answers it, and only once it is
     * visible. "Kestrel, yes" or "Kestrel, ask", or after "Kestrel" on its own a "yes" or an "ask", accepts it after the
     * third check, unless another app's audio plays, when only the card's button does; an unnamed "yes" leaves it and
     * asks for the name; "no", "dismiss", "cancel" or "stop" end it. "Kestrel" on its own leaves it and makes the next
     * utterance a named one. Unnamed speech that is no instant command, bare speech or another task phrase, which a TV
     * may say, leaves it standing and does nothing. Anything else, an unnamed instant command, a named command or one of
     * Kestrel's own requests, ends it and is routed by [route] as it would be without it; so is an utterance that started
     * once the offer was over, which finds it timed out.
     */
    fun heard(state: State, request: Request, event: Event.Heard, reading: EventReading, shown: Effect, route: (State) -> Step, converse: Converse): Step {
        val offer = state.offer ?: return route(state)
        val spokeAt = event.spokeAt
        if (spokeAt != null && offer.over(spokeAt)) return end(state, OfferNote.TIMED_OUT).then(route)
        val heard = state.copy(offer = offer.copy(named = false, answering = false))
        val answer = if (offer.visible && offer.answeredBy(spokeAt)) OfferAnswers.read(event.text, event.named, request) else null
        return when (answer) {
            OfferAnswer.ACCEPT ->
                if (state.otherAudio) keep(heard, reading.now, OfferBar.BUTTON_ONLY) else accept(heard, reading, event, converse, listOf(shown))
            OfferAnswer.NEEDS_NAME -> keep(heard, reading.now, OfferBar.NEEDS_NAME)
            OfferAnswer.DISMISS -> end(heard, OfferNote.DISMISSED).let { Step(it.state, listOf(shown) + it.effects) }
            null -> when {
                request == Request.Name -> keep(state.copy(offer = offer.copy(named = true, answering = false)), reading.now, OfferBar.NAMED)
                standsBy(state, request, event, reading) -> keep(heard, reading.now)
                else -> end(heard, OfferNote.ENDED).then(route)
            }
        }
    }

    /**
     * The owner started an utterance at [now] while the offer stands: it may finish after the deadline, while its time to
     * be transcribed runs ([OfferEffect.TimeAnswer]); the deadline stays. One that starts once the offer is over finds it
     * timed out.
     */
    fun speaking(state: State, now: Long): Step {
        val offer = state.offer ?: return Step(state)
        if (offer.over(now)) return end(state, OfferNote.TIMED_OUT)
        return Step(state.copy(offer = offer.copy(answering = true)), listOf(OfferEffect.TimeAnswer))
    }

    /**
     * The offer's own events: its card's answers, a touch elsewhere, Listening's report that it shows or cannot show, and
     * its timers. An event that names another offer than the one that stands changes nothing. At the deadline, the card
     * and the bar's words go; the offer itself ends then, unless an utterance that started in its time may still answer
     * it, when it ends once that answer's time has passed. Once the offer is over, the card's answer finds it timed out.
     */
    fun react(state: State, event: OfferEvent, reading: EventReading, converse: Converse): Step {
        val offer = state.offer?.takeIf { it.number == event.offer } ?: return Step(state)
        return when (event) {
            is OfferEvent.Shown ->
                if (offer.visible) Step(state) else Step(state.copy(offer = offer.copy(visible = true)), listOf(OfferEffect.Note(OfferNote.SHOWN)))
            is OfferEvent.Hidden -> end(state, OfferNote.ENDED)
            is OfferEvent.TimedOut -> if (offer.answering) Step(state, listOf(OfferEffect.Hide(offer.number))) else end(state, OfferNote.TIMED_OUT)
            is OfferEvent.AnswerEnded ->
                if (offer.over(reading.now)) end(state, OfferNote.TIMED_OUT) else Step(state.copy(offer = offer.copy(answering = false)))
            is OfferEvent.Touched -> end(state, OfferNote.ENDED)
            is OfferEvent.Answered -> when {
                offer.over(reading.now) -> end(state, OfferNote.TIMED_OUT)
                event.ask -> accept(state, reading, null, converse, emptyList())
                else -> end(state, OfferNote.DISMISSED)
            }
        }
    }

    /** The 10 s pause after offer number [OfferPauseEnded.offer] ended: it lets the next offer show again. */
    fun pauseEnded(state: State, event: OfferPauseEnded): Step =
        if (state.offerPause == event.offer) Step(state.copy(offerPause = null)) else Step(state)

    /**
     * The standing offer stays at [now] (section 22.7.2), and, with [bar], the bar says it with the time left to its
     * deadline; no utterance waits for its transcript any more. Once the offer is over ([Offer.over]), it ends as timed out
     * instead: nothing keeps it longer.
     */
    fun keep(state: State, now: Long, bar: OfferBar? = null): Step {
        val offer = state.offer ?: return Step(state)
        if (offer.over(now)) return end(state, OfferNote.TIMED_OUT)
        val kept = offer.copy(answering = false)
        return Step(state.copy(offer = kept), listOfNotNull(bar?.let { Effect.Show(Feedback.Offer(kept, offer.deadline - now, it)) }))
    }

    /**
     * Ends the standing offer with [note]: its card and its words go, and Kestrel forgets the words. Only an offer that
     * was visible counts its end in the activity log. Every end but an acceptance holds the next offer back for 10 s, while
     * Kestrel is on.
     */
    fun end(state: State, note: OfferNote): Step {
        val offer = state.offer ?: return Step(state)
        val paused = note != OfferNote.ACCEPTED && state.mode != Mode.OFF
        return Step(
            state.copy(
                offer = null,
                work = if (state.work == Work.OFFERING) Work.IDLE else state.work,
                offerPause = if (paused) offer.number else state.offerPause,
            ),
            listOfNotNull(
                OfferEffect.Hide(offer.number),
                OfferEffect.Note(note).takeIf { offer.visible },
                OfferEffect.TimePause.takeIf { paused },
            ),
        )
    }

    /**
     * After every step (section 22.7.2): a standing offer whose activity another took, or for which an exclusion became
     * true, ends at once, and the bar and the card drop its words.
     */
    fun endIfExcluded(step: Step, reading: EventReading): Step {
        val state = step.state
        if (state.offer == null) return step
        if (state.work == Work.OFFERING && exclusion(state, reading.focus) == null) return step
        val ended = end(state, OfferNote.ENDED)
        return Step(ended.state, step.effects + ended.effects)
    }

    // Section 22.7.2: whether an utterance that is no answer leaves the offer standing: unnamed speech that Kestrel's own
    // requests do not read (anything for the instant commands, and a "stop" or "cancel" without the name) and that the
    // routing of section 9.5 reads as no instant command, so bare speech or a task phrase. An unnamed instant command runs
    // as usual and ends the offer.
    private fun standsBy(state: State, request: Request, event: Event.Heard, reading: EventReading): Boolean {
        val text = when {
            request is Request.Other -> request.text
            request == Request.Stop(named = false) -> event.text.trim()
            else -> return false
        }
        val routed = InstantRouting.route(text, state.apps, reading.dictates(text)) ?: return true
        return routed.command is Command.Bare
    }

    // Section 22.7.2: the owner accepted the offer with his name or the card's Ask. After the third check of the
    // exclusions, the phrase goes to the conversation as a spoken command, exactly as if he had said "Kestrel" before it:
    // its record's request is the phrase as the card showed it. [heard] is the acceptance's transcript, or null for the
    // card.
    private fun accept(state: State, reading: EventReading, heard: Event.Heard?, converse: Converse, first: List<Effect>): Step {
        val offer = state.offer ?: return Step(state)
        if (exclusion(state, reading.focus) != null) return end(state, OfferNote.ENDED)
        return end(state, OfferNote.ACCEPTED).then { converse(it, InputIntent.Command(offer.phrase.text), heard, first) }
    }
}
