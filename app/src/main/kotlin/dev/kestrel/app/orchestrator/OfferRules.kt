package dev.kestrel.app.orchestrator

import dev.kestrel.commands.TaskPhrase

/**
 * A standing "Ask Kestrel?" offer (design spec, section 22.7.2): its [number], which its card, its timer and the answers
 * name; the [phrase] that the agent would get; and its [deadline], the moment on [EventReader.clock]'s clock at which it
 * times out, [OfferRules.MILLIS] after it showed. The deadline is the one time that both the timer and the bar's seconds
 * read, and nothing moves it. Its text form shows no words.
 */
data class Offer(val number: Int, val phrase: TaskPhrase, val deadline: Long) {
    override fun toString() = "Offer($number, ${phrase.kind}, ${phrase.text.length} characters, deadline=$deadline)"
}

/** That an offer showed, or how it ended, as the activity log counts it, without words (section 22.7.4). */
enum class OfferNote(val text: String) {
    SHOWN("Ask Kestrel offer: shown"),
    ACCEPTED("Ask Kestrel offer: accepted"),
    DISMISSED("Ask Kestrel offer: dismissed"),
    ENDED("Ask Kestrel offer: ended"),
    TIMED_OUT("Ask Kestrel offer: timed out"),
}

/**
 * What the feedback bar says while an offer stands (section 22.7.2): the offer itself ([ASK]); the name that an unnamed
 * "yes" lacked ([NEEDS_NAME]); or that only the card's button counts while another app's audio plays ([BUTTON_ONLY]).
 */
enum class OfferBar { ASK, NEEDS_NAME, BUTTON_ONLY }

/** Why no offer may stand: section 22.7.2's exclusions, in the order in which [OfferRules.exclusion] reads them. */
enum class OfferExclusion {
    SWITCHED_OFF,
    CALL,
    NOT_LISTENING,
    SCREEN_OFF,
    MICROPHONE_BLOCKED,
    GOAL_OPEN,
    BUSY,
    PAUSE,
    SENSITIVE_FIELD,
    DICTATING,
    TYPING,
    AGENT_FREE,
}

/**
 * The "Ask Kestrel?" offer's own rules (design spec, sections 22.7.2 and 22.7.3), which [Rules] calls: the exclusions,
 * read from the state that the rules hold and from what has the focus; the offer's show, its words on the bar, and its
 * end with its note and, unless the owner accepted it or Kestrel is off, the 10 s pause. The answers to it are read in
 * [Rules], because they route the utterances that are no answer as every other utterance.
 */
internal object OfferRules {
    /** How long an offer stands from the moment that it shows, as a fixed constant (section 22.7.2). */
    const val MILLIS = 8_000L

    /** How long an offer that ended without an acceptance holds the next one back (section 22.7.2). */
    const val PAUSE_MILLIS = 10_000L

    /** The whole seconds that the bar shows for [millisLeft] to the deadline: a part of a second counts as a second. */
    fun secondsLeft(millisLeft: Long): Int = ((millisLeft + 999) / 1_000).toInt()

    /**
     * The first exclusion that holds in [state] with [focus], or null when an offer may stand. A standing offer
     * ([Work.OFFERING]) is no work that excludes itself.
     */
    fun exclusion(state: State, focus: InputFocus): OfferExclusion? = when {
        !state.offerToAsk -> OfferExclusion.SWITCHED_OFF
        state.inCall -> OfferExclusion.CALL
        state.mode != Mode.LISTENING -> OfferExclusion.NOT_LISTENING
        !state.screenOn -> OfferExclusion.SCREEN_OFF
        state.micBusy -> OfferExclusion.MICROPHONE_BLOCKED
        state.goal != null -> OfferExclusion.GOAL_OPEN
        (state.work != Work.IDLE && state.work != Work.OFFERING) || state.asking || state.openQuestion != null ||
            state.conversation.ownRequest -> OfferExclusion.BUSY
        state.offerPause != null -> OfferExclusion.PAUSE
        focus.privateInput != null -> OfferExclusion.SENSITIVE_FIELD
        focus.dictating -> OfferExclusion.DICTATING
        focus.typing -> OfferExclusion.TYPING
        focus.front != null && state.agentFree.isAgentFree(focus.front) -> OfferExclusion.AGENT_FREE
        else -> null
    }

    /**
     * Shows the offer of [phrase] at [now]: its deadline is [now] + [MILLIS]; its card, its words on the bar with the whole
     * time left, its timer to the deadline and its note.
     */
    fun show(state: State, phrase: TaskPhrase, now: Long): Step {
        val offer = Offer(state.offers + 1, phrase, deadline = now + MILLIS)
        return Step(
            state.copy(work = Work.OFFERING, offers = offer.number, offer = offer),
            listOf(
                Effect.ShowOffer(offer),
                Effect.Show(Feedback.Offer(offer, MILLIS, OfferBar.ASK)),
                Effect.TimeOffer(offer.deadline),
                Effect.NoteOffer(OfferNote.SHOWN),
            ),
        )
    }

    /**
     * The standing offer stays at [now], and the bar says [bar] with the time left to the same deadline; the timer runs
     * to that deadline again. Past the deadline, the offer ends as timed out instead: nothing keeps it longer.
     */
    fun keep(state: State, bar: OfferBar, now: Long): Step {
        val offer = state.offer ?: return Step(state)
        if (now >= offer.deadline) return end(state, OfferNote.TIMED_OUT)
        return Step(state, listOf(Effect.Show(Feedback.Offer(offer, offer.deadline - now, bar)), Effect.TimeOffer(offer.deadline)))
    }

    /**
     * An utterance started while the offer stands ([Event.Speaking]): its timer waits until the deadline, or, when the
     * deadline comes first, until the answer has had its time to finish (section 22.7.2). The deadline stays.
     */
    fun answering(state: State): Step {
        val offer = state.offer ?: return Step(state)
        return Step(state, listOf(Effect.TimeOffer(offer.deadline, answering = true)))
    }

    /**
     * The utterance that started ended without words ([Event.NothingHeard]) at [now]: the timer runs to the deadline again,
     * or the offer ends as timed out when the deadline has passed.
     */
    fun rearm(state: State, now: Long): Step {
        val offer = state.offer ?: return Step(state)
        if (now >= offer.deadline) return end(state, OfferNote.TIMED_OUT)
        return Step(state, listOf(Effect.TimeOffer(offer.deadline)))
    }

    /**
     * Ends the standing offer with [note]: its card and its words go, and Kestrel forgets the words. Every end but an
     * acceptance holds the next offer back for 10 s, while Kestrel is on.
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
            listOfNotNull(Effect.EndOffer(offer.number), Effect.NoteOffer(note), Effect.TimeOfferPause.takeIf { paused }),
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
}
