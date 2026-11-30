package dev.kestrel.app.orchestrator

import dev.kestrel.commands.Command
import dev.kestrel.commands.CommandResult
import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.Outcome
import dev.kestrel.commands.TaskPhrase
import dev.kestrel.commands.WorkProfile
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.SensitiveKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "Ask Kestrel?" offer in the Orchestrator's rules (design spec, section 22.7.2): its trigger, every exclusion and its
 * three checks, every way in which it ends, the 10 s pause, the named acceptance as a spoken command, and that no text
 * form shows its words.
 */
class OfferRulesTest {
    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    private val listening = State(mode = Mode.LISTENING, apps = InstalledApps(listOf(App("Gmail"), App("Clock")), WorkProfile.ABSENT))
    private val phrase = "Open Gmail and find emails from Turkish Airlines"

    // Shown at 0 on the rules' clock, so its deadline is 8 s later.
    private val offer = Offer(1, TaskPhrase(Command.Bare.of(phrase), TaskPhrase.Kind.APP_AND_TASK), deadline = 8_000)

    private fun heard(text: String, named: Boolean = false, spokeAt: Long? = null) = Event.Heard(text, named = named, spokeAt = spokeAt)

    // [focus] null: what has the focus could not be read.
    private fun next(state: State, event: Event, focus: InputFocus? = InputFocus.NONE, now: Long = 0) =
        Rules.next(state, event, EventReading(focus = { focus }, now = { now }))

    private fun ignored(command: Int) = Event.CommandEnded(command, CommandResult(Outcome.IGNORED))

    // The phrase, routed and run as bare speech that acted on nothing at [now]: the offer stands, unless an exclusion holds.
    private fun offered(state: State = listening, text: String = phrase, focus: InputFocus = InputFocus.NONE, now: Long = 0): Step {
        val routed = next(state, heard(text), focus, now)
        return next(routed.state, ignored(routed.state.command), focus, now)
    }

    private val standing: State get() = offered().state

    private fun assertEnded(name: String, step: Step, note: OfferNote) {
        assertNull(name, step.state.offer)
        assertTrue(name, Effect.EndOffer(1) in step.effects)
        assertTrue(name, Effect.NoteOffer(note) in step.effects)
        assertFalse(name, step.effects.any { it is Effect.Converse })
    }

    @Test
    fun aTaskPhraseRunsAsBareSpeechAndTheOfferShowsWhenItActedOnNothing() {
        val routed = next(listening, heard(phrase))
        assertEquals(Effect.RunCommand(1, Command.Bare.of(phrase), phrase), routed.effects.last())
        assertEquals(offer.phrase, routed.state.candidate)

        val step = next(routed.state, ignored(1))

        assertEquals(Work.OFFERING, step.state.work)
        assertEquals(offer, step.state.offer)
        assertNull(step.state.candidate)
        assertEquals(
            listOf(Effect.ShowOffer(offer), Effect.Show(Feedback.Offer(offer, 8_000, OfferBar.ASK)), Effect.TimeOffer(8_000), Effect.NoteOffer(OfferNote.SHOWN)),
            step.effects,
        )
        assertEquals(TaskPhrase.Kind.NO_APP, offered(text = "Open the email from Turkish Airlines").state.offer?.phrase?.kind)
    }

    @Test
    fun aPhraseThatActedOrSaidOrShowedSomethingGetsNoOffer() {
        val routed = next(listening, heard(phrase)).state
        for (result in listOf(
            CommandResult(Outcome.DONE), CommandResult(Outcome.FAILED, say = "The command failed."),
            CommandResult(Outcome.IGNORED, show = "Shown"), CommandResult(Outcome.CANCELLED),
        )) {
            val step = next(routed, Event.CommandEnded(1, result))
            assertNull(result.toString(), step.state.offer)
            assertFalse(result.toString(), step.effects.any { it is Effect.ShowOffer })
        }
        // A short phrase that names no app is no task phrase.
        assertNull(next(listening, heard("Open Quorbex Zyntal.")).state.candidate)
    }

    private class Excluded(val state: State, val focus: InputFocus?, val reason: OfferExclusion)

    @Test
    fun everyExclusionAtTheRouteLeavesThePhraseBareSpeechWithoutAnOffer() {
        val cases = listOf(
            "the switch is off" to Excluded(listening.copy(offerToAsk = false), InputFocus.NONE, OfferExclusion.SWITCHED_OFF),
            "a password field" to Excluded(listening, InputFocus(privateInput = SensitiveKind.PASSWORD), OfferExclusion.SENSITIVE_FIELD),
            "a credentials field" to Excluded(listening, InputFocus(privateInput = SensitiveKind.CREDENTIAL), OfferExclusion.SENSITIVE_FIELD),
            "a data-sensitive element" to Excluded(listening, InputFocus(privateInput = SensitiveKind.DATA_SENSITIVE), OfferExclusion.SENSITIVE_FIELD),
            "dictation" to Excluded(listening, InputFocus(dictating = true), OfferExclusion.DICTATING),
            "a text field with the keyboard" to Excluded(listening, InputFocus(typing = true), OfferExclusion.TYPING),
            "an agent-free app" to
                Excluded(listening.copy(agentFree = AgentFreeApps(added = setOf("com.example.bank"))), InputFocus(front = "com.example.bank"), OfferExclusion.AGENT_FREE),
            "Kestrel's own screen" to Excluded(listening, InputFocus(front = "dev.kestrel"), OfferExclusion.AGENT_FREE),
            "an unknown focus" to Excluded(listening, null, OfferExclusion.FOCUS_UNKNOWN),
            "the 10 s pause" to Excluded(listening.copy(offerPause = 7), InputFocus.NONE, OfferExclusion.PAUSE),
            "Kestrel's own request" to Excluded(listening.copy(conversation = VoiceView(open = true, ownRequest = true)), InputFocus.NONE, OfferExclusion.BUSY),
            "a goal handed over" to
                Excluded(listening.copy(conversation = VoiceView(open = true, goal = GoalPhase.HANDED_OVER)), InputFocus.NONE, OfferExclusion.GOAL_OPEN),
            "a blocked microphone" to Excluded(listening.copy(micBusy = true), InputFocus.NONE, OfferExclusion.MICROPHONE_BLOCKED),
        )
        for ((name, case) in cases) {
            val state = case.state
            val focus = case.focus
            assertEquals(name, case.reason, OfferRules.exclusion(state, focus))
            val routed = next(state, heard(phrase), focus)
            assertEquals(name, Command.Bare.of(phrase), (routed.effects.last() as Effect.RunCommand).parsed)
            assertNull(name, routed.state.candidate)
            assertNull(name, next(routed.state, ignored(routed.state.command), focus).state.offer)
        }
    }

    // Without the check right before the show, the offer would show and the check after the step would end it at once: so
    // nothing of a show may be in the step, and no pause starts.
    @Test
    fun theExclusionsAreCheckedAgainRightBeforeTheOfferShows() {
        val routed = next(listening, heard(phrase)).state
        val cases = listOf(
            "dictation" to Excluded(routed, InputFocus(dictating = true), OfferExclusion.DICTATING),
            "a password field" to Excluded(routed, InputFocus(privateInput = SensitiveKind.PASSWORD), OfferExclusion.SENSITIVE_FIELD),
            "a text field with the keyboard" to Excluded(routed, InputFocus(typing = true), OfferExclusion.TYPING),
            "an unknown focus" to Excluded(routed, null, OfferExclusion.FOCUS_UNKNOWN),
            "the switch is off" to Excluded(routed.copy(offerToAsk = false), InputFocus.NONE, OfferExclusion.SWITCHED_OFF),
        )
        for ((name, case) in cases) {
            val step = next(case.state, ignored(1), case.focus)
            assertEquals(name, case.reason, OfferRules.exclusion(step.state, case.focus))
            assertNull(name, step.state.offer)
            assertFalse(name, step.effects.any { it is Effect.ShowOffer })
            assertFalse(name, Effect.NoteOffer(OfferNote.SHOWN) in step.effects)
            assertNull(name, step.state.offerPause)
        }
    }

    @Test
    fun kestrelYesOrAskAcceptsAsASpokenCommandWhoseRequestIsThePhrase() {
        for (said in listOf("Kestrel, yes", "Kestrel, ask please")) {
            val yes = heard(said, named = true)
            val step = next(standing, yes)

            assertEquals(said, Work.IDLE, step.state.work)
            assertNull(said, step.state.offer)
            assertNull(said, step.state.offerPause)
            assertEquals(
                said,
                listOf(Effect.EndOffer(1), Effect.NoteOffer(OfferNote.ACCEPTED), Effect.Show(Feedback.Heard(said)), Effect.Converse(InputIntent.Command(phrase), yes)),
                step.effects,
            )
        }
        assertEquals(
            listOf(Effect.EndOffer(1), Effect.NoteOffer(OfferNote.ACCEPTED), Effect.Converse(InputIntent.Command(phrase), null)),
            next(standing, Event.OfferAnswered(1, ask = true)).effects,
        )
    }

    @Test
    fun anExclusionAtTheAcceptanceEndsTheOfferAndAsksNothing() {
        assertEnded("a sensitive field", next(standing, heard("Kestrel, yes", named = true), InputFocus(privateInput = SensitiveKind.CREDENTIAL)), OfferNote.ENDED)
        assertEnded("the card with the keyboard up", next(standing, Event.OfferAnswered(1, ask = true), InputFocus(typing = true)), OfferNote.ENDED)
        assertEnded("an unknown focus", next(standing, heard("Kestrel, yes", named = true), focus = null), OfferNote.ENDED)
        assertEnded("the card with an unknown focus", next(standing, Event.OfferAnswered(1, ask = true), focus = null), OfferNote.ENDED)
    }

    @Test
    fun anUnnamedYesLeavesTheOfferStandingAndTheBarAsksForTheName() {
        for (said in listOf("yes", "Yes please.", "ask", "Do it.", "Go ahead.")) {
            val step = next(standing, heard(said))

            assertEquals(said, Work.OFFERING, step.state.work)
            assertEquals(said, offer, step.state.offer)
            assertEquals(said, listOf(Effect.Show(Feedback.Offer(offer, 8_000, OfferBar.NEEDS_NAME)), Effect.TimeOffer(8_000)), step.effects)
        }
    }

    @Test
    fun aStrayKestrelYesWithoutAnOfferGoesToTheConversationAsEveryCommandDoes() {
        val yes = heard("Kestrel, yes", named = true)

        assertEquals(Effect.Converse(InputIntent.Command("yes"), yes), next(listening, yes).effects.last())
        assertEquals(Step(listening), next(listening, Event.OfferAnswered(1, ask = true)))
    }

    @Test
    fun whileAnotherAppsAudioPlaysOnlyTheCardsAskAccepts() {
        val playing = standing.copy(otherAudio = true)

        val named = next(playing, heard("Kestrel, yes", named = true))

        assertEquals(offer, named.state.offer)
        assertEquals(listOf(Effect.Show(Feedback.Offer(offer, 8_000, OfferBar.BUTTON_ONLY)), Effect.TimeOffer(8_000)), named.effects)
        assertEquals(Effect.Converse(InputIntent.Command(phrase), null), next(named.state, Event.OfferAnswered(1, ask = true)).effects.last())
    }

    @Test
    fun noDismissCancelStopAndTheCardsDismissEndItWithoutAskingAndStartThePause() {
        for ((said, named) in listOf("no" to false, "No thanks." to false, "Kestrel, no" to true, "dismiss" to false, "cancel" to false, "stop" to false, "Kestrel, stop" to true)) {
            val step = next(standing, heard(said, named))
            assertEnded(said, step, OfferNote.DISMISSED)
            assertEquals(said, 1, step.state.offerPause)
            assertTrue(said, Effect.TimeOfferPause in step.effects)
        }
        assertEnded("the card's Dismiss", next(standing, Event.OfferAnswered(1, ask = false)), OfferNote.DISMISSED)
    }

    @Test
    fun theTimeoutAndATouchElsewhereEndItAndAStaleOneChangesNothing() {
        assertEnded("the timeout", next(standing, Event.OfferTimedOut(1)), OfferNote.TIMED_OUT)
        assertEnded("a touch", next(standing, Event.OfferTouched(1)), OfferNote.ENDED)
        assertEquals(Step(standing), next(standing, Event.OfferTimedOut(2)))
        assertEquals(Step(standing), next(standing, Event.OfferTouched(2)))
    }

    @Test
    fun anyOtherUtteranceEndsTheOfferAndIsRoutedAsWithoutIt() {
        val named = heard("Kestrel, open the weather", named = true)
        val step = next(standing, named)
        assertNull(step.state.offer)
        assertTrue(Effect.NoteOffer(OfferNote.ENDED) in step.effects)
        assertEquals(Effect.Converse(InputIntent.Command("open the weather"), named), step.effects.last())

        val scroll = next(standing, heard("Scroll down."))
        assertNull(scroll.state.offer)
        assertTrue(scroll.effects.last() is Effect.RunCommand)

        // Another task phrase runs as bare speech, and the pause keeps its own offer back.
        val other = next(standing, heard("Open the email from Turkish Airlines"))
        assertNull(other.state.candidate)
        assertNull(next(other.state, ignored(other.state.command)).state.offer)
    }

    @Test
    fun aChangeThatMakesAnExclusionTrueEndsTheStandingOfferAtOnce() {
        class Change(val event: Event, val focus: InputFocus?, val reason: OfferExclusion)
        val changes = listOf(
            "a sensitive field" to Change(Event.ScreenSettled, InputFocus(privateInput = SensitiveKind.PASSWORD), OfferExclusion.SENSITIVE_FIELD),
            "a text field with the keyboard" to Change(Event.ScreenSettled, InputFocus(typing = true), OfferExclusion.TYPING),
            "dictation" to Change(Event.ScreenSettled, InputFocus(dictating = true), OfferExclusion.DICTATING),
            "an agent-free app" to Change(Event.ScreenSettled, InputFocus(front = "dev.kestrel"), OfferExclusion.AGENT_FREE),
            "an unknown focus" to Change(Event.ScreenSettled, null, OfferExclusion.FOCUS_UNKNOWN),
            "a goal" to Change(Event.ConversationChanged(VoiceView(open = true, goal = GoalPhase.ACTING)), InputFocus.NONE, OfferExclusion.GOAL_OPEN),
            "a question" to Change(Event.ChannelAsks(4, "Send it?", QuestionKind.CONFIRM), InputFocus.NONE, OfferExclusion.BUSY),
            "a pause" to Change(Event.Pause, InputFocus.NONE, OfferExclusion.NOT_LISTENING),
            "the screen off" to Change(Event.Screen(on = false), InputFocus.NONE, OfferExclusion.SCREEN_OFF),
            "a call" to Change(Event.CallState(CallState.RINGING), InputFocus.NONE, OfferExclusion.CALL),
            "a blocked microphone" to Change(Event.MicBusy(busy = true), InputFocus.NONE, OfferExclusion.MICROPHONE_BLOCKED),
            "the switch" to Change(
                Event.Options(WakeUpMode.RESUME, pauseAfterSilence = false, callCommands = false, offerToAsk = false), InputFocus.NONE, OfferExclusion.SWITCHED_OFF,
            ),
            "the assistant gesture" to Change(Event.Assist(emptyList()), InputFocus.NONE, OfferExclusion.BUSY),
        )
        for ((name, change) in changes) {
            val step = next(standing, change.event, change.focus)
            assertEnded(name, step, OfferNote.ENDED)
            // The reason that ended it, apart from the pause that its end started.
            assertEquals(name, change.reason, OfferRules.exclusion(step.state.copy(offerPause = null), change.focus))
        }
        val off = next(standing, Event.TurnOff)
        assertEnded("off", off, OfferNote.ENDED)
        assertNull(off.state.offerPause)
    }

    @Test
    fun theTenSecondPauseHoldsTheNextOfferBackUntilItEnds() {
        val dismissed = next(standing, heard("no")).state

        assertNull(offered(dismissed).state.offer)
        assertEquals(1, next(dismissed, Event.OfferPauseEnded(0)).state.offerPause)
        val again = next(dismissed, Event.OfferPauseEnded(1)).state
        assertNull(again.offerPause)
        assertEquals(2, offered(again).state.offer?.number)
    }

    // Section 22.7.2: the deadline is the moment that the offer showed plus 8 s, and the bar starts from it.
    @Test
    fun theOfferHasOneDeadlineEightSecondsAfterItShowed() {
        val step = offered(now = 1_000)
        val shown = checkNotNull(step.state.offer)

        assertEquals(9_000, shown.deadline)
        assertTrue(Effect.TimeOffer(9_000) in step.effects)
        assertTrue(Effect.Show(Feedback.Offer(shown, 8_000, OfferBar.ASK)) in step.effects)
    }

    // An utterance that starts before the deadline may finish, but nothing moves the deadline: no utterance without words,
    // and no transcript that keeps the offer, which ends at once as timed out when the deadline has passed.
    @Test
    fun anAnswerThatStartedInTimeMayFinishAndNothingMovesTheDeadline() {
        assertEquals(listOf(Effect.TimeOffer(8_000, answering = true)), next(standing, Event.Speaking, now = 7_000).effects)
        val nothing = next(standing, Event.NothingHeard, now = 5_000)
        assertEquals(listOf(Effect.TimeOffer(8_000)), nothing.effects)
        assertEquals(offer, nothing.state.offer)
        assertEnded("nothing heard after the deadline", next(standing, Event.NothingHeard, now = 8_500), OfferNote.TIMED_OUT)

        val early = next(standing, heard("yes"), now = 5_000)
        assertEquals(listOf(Effect.Show(Feedback.Offer(offer, 3_000, OfferBar.NEEDS_NAME)), Effect.TimeOffer(8_000)), early.effects)
        assertEnded("an unnamed yes after the deadline", next(standing, heard("yes"), now = 9_000), OfferNote.TIMED_OUT)
        val playing = standing.copy(otherAudio = true)
        assertEnded("a named yes during audio after the deadline", next(playing, heard("Kestrel, yes", named = true), now = 9_000), OfferNote.TIMED_OUT)
    }

    // Section 22.7.2: nothing keeps or accepts the offer once its deadline has passed, also before the timer's end reaches
    // the rules: an utterance that starts then, a transcript of one that started then, which is routed as it would be
    // without the offer, and the card's answer. A named "yes" that the owner started in time may still finish.
    @Test
    fun nothingKeepsOrAcceptsTheOfferOnceItIsOver() {
        assertEnded("an utterance that starts at the deadline", next(standing, Event.Speaking, now = 8_000), OfferNote.TIMED_OUT)

        val late = heard("Kestrel, yes", named = true, spokeAt = 8_000)
        val step = next(standing, late, now = 8_400)
        assertNull(step.state.offer)
        assertTrue(Effect.NoteOffer(OfferNote.TIMED_OUT) in step.effects)
        assertFalse(Effect.NoteOffer(OfferNote.ACCEPTED) in step.effects)
        assertEquals(Effect.Converse(InputIntent.Command("yes"), late), step.effects.last())
        assertEquals(Effect.Converse(InputIntent.Command("yes"), late), next(next(standing, Event.OfferTimedOut(1)).state, late).effects.last())

        val inTime = heard("Kestrel, yes", named = true, spokeAt = 7_900)
        assertEquals(Effect.Converse(InputIntent.Command(phrase), inTime), next(standing, inTime, now = 9_500).effects.last())

        assertEnded("the card's Ask after the deadline", next(standing, Event.OfferAnswered(1, ask = true), now = 8_000), OfferNote.TIMED_OUT)
        assertEnded("the card's Dismiss after the deadline", next(standing, Event.OfferAnswered(1, ask = false), now = 8_000), OfferNote.TIMED_OUT)
    }

    // "Kestrel" on its own is another utterance: it ends the offer and waits for a command, and the "yes" after it is the
    // command "yes", as without an offer, never an acceptance (the plan's decision).
    @Test
    fun kestrelAloneEndsTheOfferAndTheYesAfterItIsACommandOfItsOwn() {
        val name = next(standing, heard("Kestrel", named = true))
        assertNull(name.state.offer)
        assertTrue(Effect.NoteOffer(OfferNote.ENDED) in name.effects)
        assertEquals(Work.AWAITING_TASK, name.state.work)
        assertTrue(Effect.Say(Reply.Yes) in name.effects)

        val yes = heard("yes")
        val step = next(name.state, yes)

        assertEquals(Effect.Converse(InputIntent.Command("yes"), yes), step.effects.last())
        assertFalse(Effect.NoteOffer(OfferNote.ACCEPTED) in step.effects)
    }

    @Test
    fun noTextFormShowsTheWords() {
        val routed = next(listening, heard(phrase)).state
        for (printed in listOf(standing.toString(), routed.toString(), offer.toString(), Effect.ShowOffer(offer).toString(), Feedback.Offer(offer, 8_000, OfferBar.ASK).toString())) {
            assertFalse(printed, "Turkish" in printed)
        }
    }

    @Test
    fun theSwitchTheAgentFreeAppsAndTheOtherAudioReachTheState() {
        val bank = AgentFreeApps(added = setOf("com.example.bank"))

        assertFalse(next(listening, Event.Options(WakeUpMode.RESUME, pauseAfterSilence = false, callCommands = false, offerToAsk = false)).state.offerToAsk)
        assertEquals(bank, next(listening, Event.AgentFree(bank)).state.agentFree)
        assertTrue(next(listening, Event.OtherAudio(playing = true)).state.otherAudio)
        assertFalse("bank" in Event.AgentFree(bank).toString())
        assertTrue(State().agentFree.isAgentFree("dev.kestrel"))
    }
}
