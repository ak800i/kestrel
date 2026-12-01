package dev.kestrel.app.orchestrator

import dev.kestrel.commands.TaskPhrase

/**
 * A standing "Ask Kestrel?" offer (design spec, section 22.7.2): its [number], which its card, its timers and the answers
 * name; the [phrase] that the agent would get; and its [deadline], the moment on [EventReader.clock]'s clock at which it
 * times out, [OfferRules.MILLIS] after it showed. The deadline is the one time that the timer, the bar's seconds and every
 * answer read, and nothing moves it. [visible]: Listening reported that its card and its words show ([OfferEvent.Shown]);
 * only a visible offer counts as shown and takes a spoken answer. [named]: the owner said "Kestrel" on its own while it
 * stood, so the next utterance is read as after the name. [answering]: an utterance started before the deadline and has
 * no transcript yet, so it may still finish after the deadline. Its text form shows no words.
 */
data class Offer(
    val number: Int,
    val phrase: TaskPhrase,
    val deadline: Long,
    val visible: Boolean = false,
    val named: Boolean = false,
    val answering: Boolean = false,
) {
    /** The moment that the offer showed, on the deadline's clock. */
    val shownAt: Long get() = deadline - OfferRules.MILLIS

    /** Whether the offer is over at [time], on the deadline's clock: from its deadline on, nothing keeps or accepts it. */
    fun over(time: Long): Boolean = time >= deadline

    /**
     * Whether an utterance that the owner started at [spokeAt] may answer the offer: one that started once the offer
     * showed and before its deadline. An utterance whose start is not known (null) counts as one in time.
     */
    fun answeredBy(spokeAt: Long?): Boolean = spokeAt == null || (spokeAt >= shownAt && !over(spokeAt))

    override fun toString() =
        "Offer($number, ${phrase.kind}, ${phrase.text.length} characters, deadline=$deadline, visible=$visible, named=$named, answering=$answering)"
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
 * "yes" lacked ([NEEDS_NAME]); that Kestrel heard its name on its own and waits for the answer after it ([NAMED]); or
 * that only the card's button counts while another app's audio plays ([BUTTON_ONLY]).
 */
enum class OfferBar { ASK, NEEDS_NAME, NAMED, BUTTON_ONLY }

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
    FOCUS_UNKNOWN,
    SENSITIVE_FIELD,
    DICTATING,
    TYPING,
    AGENT_FREE,
}

/** An event about "Ask Kestrel?" offer number [offer] (design spec, section 22.7.2), which [OfferRules.react] reads. */
sealed interface OfferEvent : Event {
    val offer: Int

    /** Listening shows offer number [offer]'s card and its words on the bar. */
    data class Shown(override val offer: Int) : OfferEvent

    /**
     * Listening could not show offer number [offer]'s card or its words, or stopped showing them, because what has the
     * focus is unknown or private input (section 13.5).
     */
    data class Hidden(override val offer: Int) : OfferEvent

    /** Offer number [offer]'s deadline, 8 s after it showed, has come. */
    data class TimedOut(override val offer: Int) : OfferEvent

    /** The time to finish and transcribe an utterance that the owner started while offer number [offer] stood has passed. */
    data class AnswerEnded(override val offer: Int) : OfferEvent

    /** The owner tapped Ask ([ask]) or Dismiss on offer number [offer]'s card. */
    data class Answered(override val offer: Int, val ask: Boolean) : OfferEvent

    /** The owner touched the screen outside offer number [offer]'s card (section 14.1). */
    data class Touched(override val offer: Int) : OfferEvent
}

/** The 10 s after offer number [offer] ended without an acceptance have passed (design spec, section 22.7.2). */
data class OfferPauseEnded(val offer: Int) : Event

/** What the rules have done for an "Ask Kestrel?" offer (design spec, section 22.7.2). */
sealed interface OfferEffect : Effect {
    /**
     * Shows [offer]'s card with Ask and Dismiss, which a touch outside it also ends, while it may show. Its answers come
     * back as [OfferEvent.Answered] and [OfferEvent.Touched], and whether it shows as [OfferEvent.Shown] or
     * [OfferEvent.Hidden].
     */
    data class ShowCard(val offer: Offer) : OfferEffect {
        override fun toString() = "ShowCard(${offer.number})"
    }

    /**
     * Offer number [offer]'s card goes, and its words leave the bar: it ended, or its deadline came while an answer that
     * started in its time may still finish.
     */
    data class Hide(val offer: Int) : OfferEffect

    /** Writes [note] to the activity log, without words (section 22.7.4). */
    data class Note(val note: OfferNote) : OfferEffect

    /** Starts the timer of the standing offer's deadline ([OfferEvent.TimedOut]), [deadline] on [EventReader.clock]'s clock. */
    data class TimeDeadline(val deadline: Long) : OfferEffect

    /**
     * Starts the timer of the time to finish and transcribe the utterance that the owner started while the offer stands
     * ([OfferEvent.AnswerEnded]), in place of the one that runs.
     */
    data object TimeAnswer : OfferEffect

    /** Starts the timer of the 10 s pause after an offer's end ([OfferPauseEnded]). */
    data object TimePause : OfferEffect
}
