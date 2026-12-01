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
 * three checks, Listening's report of whether it shows, every way in which it ends and every utterance that leaves it
 * standing, the 10 s pause, the named acceptance as a spoken command, and that no text form shows its words.
 */
class OfferRulesTest {
    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    private val listening = State(mode = Mode.LISTENING, apps = InstalledApps(listOf(App("Gmail"), App("Clock")), WorkProfile.ABSENT))
    private val phrase = "Open Gmail and find emails from Turkish Airlines"

    // Shown at 0 on the rules' clock, so its deadline is 8 s later; [visible] once Listening reported that it shows.
    private val offer = Offer(1, TaskPhrase(Command.Bare.of(phrase), TaskPhrase.Kind.APP_AND_TASK), deadline = 8_000)
    private val visible = offer.copy(visible = true)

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

    // The offer as it stands once Listening reported that its card and its words show.
    private val standing: State get() = next(offered().state, OfferEvent.Shown(1)).state

    private fun assertEnded(name: String, step: Step, note: OfferNote) {
        assertNull(name, step.state.offer)
        assertTrue(name, OfferEffect.Hide(1) in step.effects)
        assertTrue(name, OfferEffect.Note(note) in step.effects)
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
        assertEquals(listOf(OfferEffect.ShowCard(offer), Effect.Show(Feedback.Offer(offer, 8_000, OfferBar.ASK)), OfferEffect.TimeDeadline(8_000)), step.effects)
        assertEquals(TaskPhrase.Kind.NO_APP, offered(text = "Open the email from Turkish Airlines").state.offer?.phrase?.kind)

        // It counts as shown once Listening reports that it shows, and only once.
        val shown = next(step.state, OfferEvent.Shown(1))
        assertEquals(visible, shown.state.offer)
        assertEquals(listOf(OfferEffect.Note(OfferNote.SHOWN)), shown.effects)
        assertEquals(Step(shown.state), next(shown.state, OfferEvent.Shown(1)))
        assertEquals(Step(step.state), next(step.state, OfferEvent.Shown(2)))
    }

    // Section 22.7.2: the rules alone decide whether the offer stands. When Listening cannot show its card or its words, or
    // stops showing them, it reports that, and the offer ends there; one that never showed leaves no note in the log.
    @Test
    fun anOfferThatListeningCannotShowEndsAndOnlyAShownOneCountsInTheLog() {
        val unseen = next(offered().state, OfferEvent.Hidden(1))
        assertNull(unseen.state.offer)
        assertEquals(Work.IDLE, unseen.state.work)
        assertEquals(listOf(OfferEffect.Hide(1), OfferEffect.TimePause), unseen.effects)

        assertEnded("hidden after it showed", next(standing, OfferEvent.Hidden(1)), OfferNote.ENDED)
        assertEquals(Step(standing), next(standing, OfferEvent.Hidden(2)))
        // An offer that never showed counts no end either.
        assertFalse(next(offered().state, OfferEvent.TimedOut(1)).effects.any { it is OfferEffect.Note })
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
            assertFalse(result.toString(), step.effects.any { it is OfferEffect.ShowCard })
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
            assertFalse(name, step.effects.any { it is OfferEffect.ShowCard })
            assertFalse(name, OfferEffect.Note(OfferNote.SHOWN) in step.effects)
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
                listOf(OfferEffect.Hide(1), OfferEffect.Note(OfferNote.ACCEPTED), Effect.Show(Feedback.Heard(said)), Effect.Converse(InputIntent.Command(phrase), yes)),
                step.effects,
            )
        }
        assertEquals(
            listOf(OfferEffect.Hide(1), OfferEffect.Note(OfferNote.ACCEPTED), Effect.Converse(InputIntent.Command(phrase), null)),
            next(standing, OfferEvent.Answered(1, ask = true)).effects,
        )
    }

    @Test
    fun anExclusionAtTheAcceptanceEndsTheOfferAndAsksNothing() {
        assertEnded("a sensitive field", next(standing, heard("Kestrel, yes", named = true), InputFocus(privateInput = SensitiveKind.CREDENTIAL)), OfferNote.ENDED)
        assertEnded("the card with the keyboard up", next(standing, OfferEvent.Answered(1, ask = true), InputFocus(typing = true)), OfferNote.ENDED)
        assertEnded("an unknown focus", next(standing, heard("Kestrel, yes", named = true), focus = null), OfferNote.ENDED)
        assertEnded("the card with an unknown focus", next(standing, OfferEvent.Answered(1, ask = true), focus = null), OfferNote.ENDED)
    }

    @Test
    fun anUnnamedYesLeavesTheOfferStandingAndTheBarAsksForTheName() {
        for (said in listOf("yes", "Yes please.", "ask", "Do it.", "Go ahead.")) {
            val step = next(standing, heard(said))

            assertEquals(said, Work.OFFERING, step.state.work)
            assertEquals(said, visible, step.state.offer)
            assertEquals(said, listOf(Effect.Show(Feedback.Offer(visible, 8_000, OfferBar.NEEDS_NAME))), step.effects)
        }
    }

    @Test
    fun aStrayKestrelYesWithoutAnOfferGoesToTheConversationAsEveryCommandDoes() {
        val yes = heard("Kestrel, yes", named = true)

        assertEquals(Effect.Converse(InputIntent.Command("yes"), yes), next(listening, yes).effects.last())
        assertEquals(Step(listening), next(listening, OfferEvent.Answered(1, ask = true)))
    }

    @Test
    fun whileAnotherAppsAudioPlaysOnlyTheCardsAskAccepts() {
        val playing = standing.copy(otherAudio = true)

        val named = next(playing, heard("Kestrel, yes", named = true))

        assertEquals(visible, named.state.offer)
        assertEquals(listOf(Effect.Show(Feedback.Offer(visible, 8_000, OfferBar.BUTTON_ONLY))), named.effects)
        assertEquals(Effect.Converse(InputIntent.Command(phrase), null), next(named.state, OfferEvent.Answered(1, ask = true)).effects.last())
    }

    @Test
    fun noDismissCancelStopAndTheCardsDismissEndItWithoutAskingAndStartThePause() {
        for ((said, named) in listOf("no" to false, "No thanks." to false, "Kestrel, no" to true, "dismiss" to false, "cancel" to false, "stop" to false, "Kestrel, stop" to true)) {
            val step = next(standing, heard(said, named))
            assertEnded(said, step, OfferNote.DISMISSED)
            assertEquals(said, 1, step.state.offerPause)
            assertTrue(said, OfferEffect.TimePause in step.effects)
        }
        assertEnded("the card's Dismiss", next(standing, OfferEvent.Answered(1, ask = false)), OfferNote.DISMISSED)
    }

    @Test
    fun theTimeoutAndATouchElsewhereEndItAndAStaleOneChangesNothing() {
        assertEnded("the timeout", next(standing, OfferEvent.TimedOut(1)), OfferNote.TIMED_OUT)
        assertEnded("a touch", next(standing, OfferEvent.Touched(1)), OfferNote.ENDED)
        assertEquals(Step(standing), next(standing, OfferEvent.TimedOut(2)))
        assertEquals(Step(standing), next(standing, OfferEvent.Touched(2)))
    }

    // Section 22.7.2: a named command, or one of Kestrel's own requests, ends the offer and is routed as it would be
    // without it.
    @Test
    fun aNamedCommandOrKestrelsOwnRequestEndsTheOfferAndIsRoutedAsWithoutIt() {
        val named = heard("Kestrel, open the weather", named = true)
        val step = next(standing, named)
        assertEnded("a named command", Step(step.state, step.effects.filter { it !is Effect.Converse }), OfferNote.ENDED)
        assertEquals(Effect.Converse(InputIntent.Command("open the weather"), named), step.effects.last())

        val paused = next(standing, heard("Stop listening."))
        assertEnded("stop listening", paused, OfferNote.ENDED)
        assertEquals(Mode.PAUSED, paused.state.mode)
    }

    // Section 22.7.2: unnamed speech that is neither an answer nor an instant command, such as a TV's talk or another
    // task phrase, leaves the offer standing to its deadline and does nothing, and the bar keeps the offer's words.
    @Test
    fun unnamedSpeechThatIsNoAnswerNorAnInstantCommandLeavesTheOfferStanding() {
        for (said in listOf("And now the weather for the weekend.", "Open the email from Turkish Airlines", "Open Clock and reply")) {
            val step = next(standing, heard(said), now = 2_000)

            assertEquals(said, Work.OFFERING, step.state.work)
            assertEquals(said, visible, step.state.offer)
            assertEquals(said, standing.command, step.state.command)
            assertEquals(said, emptyList<Effect>(), step.effects)
        }
        val talk = next(standing, heard("And now the weather for the weekend.")).state
        assertEnded("the deadline after it", next(talk, OfferEvent.TimedOut(1)), OfferNote.TIMED_OUT)
    }

    // Section 22.7.2: an unnamed instant command runs as usual and ends the offer, as it did before the offer existed.
    @Test
    fun anUnnamedInstantCommandEndsTheOfferAndRuns() {
        for ((said, command) in listOf("Scroll down." to "Scroll", "Open Clock." to "OpenApp")) {
            val step = next(standing, heard(said))

            assertEnded(said, Step(step.state, step.effects.filter { it !is Effect.RunCommand }), OfferNote.ENDED)
            val run = step.effects.last() as Effect.RunCommand
            assertEquals(said, command, run.parsed.javaClass.simpleName)
            assertEquals(said, Work.RUNNING_COMMAND, step.state.work)
        }
    }

    // Section 22.7.2: "Kestrel" on its own leaves the offer standing and makes the next utterance a named one: a "yes" or
    // an "ask" then accepts it within its deadline, and anything else is a named command, which ends it.
    @Test
    fun kestrelAloneKeepsTheOfferAndTheYesAfterItAcceptsIt() {
        val name = next(standing, heard("Kestrel", named = true), now = 2_000)
        assertEquals(Work.OFFERING, name.state.work)
        assertEquals(visible.copy(named = true), name.state.offer)
        assertEquals(listOf(Effect.Show(Feedback.Offer(visible.copy(named = true), 6_000, OfferBar.NAMED))), name.effects)

        for (said in listOf("yes", "Ask, please.")) {
            val answer = heard(said, spokeAt = 3_000)
            val step = next(name.state, answer, now = 4_000)
            assertEquals(said, Effect.Converse(InputIntent.Command(phrase), answer), step.effects.last())
            assertTrue(said, OfferEffect.Note(OfferNote.ACCEPTED) in step.effects)
        }

        val command = heard("open the weather", spokeAt = 3_000)
        val other = next(name.state, command, now = 4_000)
        assertEnded("a command after the name", Step(other.state, other.effects.filter { it !is Effect.Converse }), OfferNote.ENDED)
        assertEquals(Effect.Converse(InputIntent.Command("open the weather"), command), other.effects.last())

        assertEnded("no after the name", next(name.state, heard("no", spokeAt = 3_000), now = 4_000), OfferNote.DISMISSED)
        assertEquals(
            listOf(Effect.Show(Feedback.Offer(visible, 4_000, OfferBar.BUTTON_ONLY))),
            next(name.state.copy(otherAudio = true), heard("yes", spokeAt = 3_000), now = 4_000).effects,
        )

        // A "yes" that starts once the offer is over is read without the name, and accepts nothing.
        val late = next(name.state, heard("yes", spokeAt = 8_000), now = 8_500)
        assertNull(late.state.offer)
        assertTrue(OfferEffect.Note(OfferNote.TIMED_OUT) in late.effects)
        assertFalse(late.effects.any { it is Effect.Converse })
    }

    // Review m1 of plan 8G: only an utterance that started once the offer showed answers it, and only once Listening
    // reported that it shows; an earlier one counts as it would without the offer.
    @Test
    fun anAnswerThatStartedBeforeTheOfferShowedDoesNotCount() {
        val shown = next(offered(now = 1_000).state, OfferEvent.Shown(1)).state
        val early = heard("Kestrel, yes", named = true, spokeAt = 500)
        val step = next(shown, early, now = 2_000)
        assertFalse(OfferEffect.Note(OfferNote.ACCEPTED) in step.effects)
        assertEquals(Effect.Converse(InputIntent.Command("yes"), early), step.effects.last())

        assertEquals(shown.offer, next(shown, heard("no", spokeAt = 500), now = 2_000).state.offer)

        val unseen = offered().state
        val yes = heard("Kestrel, yes", named = true)
        assertFalse(OfferEffect.Note(OfferNote.ACCEPTED) in next(unseen, yes).effects)
        assertEquals(Effect.Converse(InputIntent.Command("yes"), yes), next(unseen, yes).effects.last())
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
        assertEquals(1, next(dismissed, OfferPauseEnded(0)).state.offerPause)
        val again = next(dismissed, OfferPauseEnded(1)).state
        assertNull(again.offerPause)
        assertEquals(2, offered(again).state.offer?.number)
    }

    // Section 22.7.2: the deadline is the moment that the offer showed plus 8 s, and the bar starts from it.
    @Test
    fun theOfferHasOneDeadlineEightSecondsAfterItShowed() {
        val step = offered(now = 1_000)
        val shown = checkNotNull(step.state.offer)

        assertEquals(9_000, shown.deadline)
        assertEquals(1_000, shown.shownAt)
        assertTrue(OfferEffect.TimeDeadline(9_000) in step.effects)
        assertTrue(Effect.Show(Feedback.Offer(shown, 8_000, OfferBar.ASK)) in step.effects)
    }

    // An utterance that starts before the deadline may finish, but nothing moves the deadline: no utterance without words,
    // and no transcript that keeps the offer, which ends at once as timed out when the deadline has passed.
    @Test
    fun anAnswerThatStartedInTimeMayFinishAndNothingMovesTheDeadline() {
        val speaking = next(standing, Event.Speaking, now = 7_000)
        assertEquals(listOf(OfferEffect.TimeAnswer), speaking.effects)
        assertEquals(visible.copy(answering = true), speaking.state.offer)
        val nothing = next(speaking.state, Event.NothingHeard, now = 7_500)
        assertEquals(emptyList<Effect>(), nothing.effects)
        assertEquals(visible, nothing.state.offer)
        assertEnded("nothing heard after the deadline", next(speaking.state, Event.NothingHeard, now = 8_500), OfferNote.TIMED_OUT)

        val early = next(standing, heard("yes"), now = 5_000)
        assertEquals(listOf(Effect.Show(Feedback.Offer(visible, 3_000, OfferBar.NEEDS_NAME))), early.effects)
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
        assertTrue(OfferEffect.Note(OfferNote.TIMED_OUT) in step.effects)
        assertFalse(OfferEffect.Note(OfferNote.ACCEPTED) in step.effects)
        assertEquals(Effect.Converse(InputIntent.Command("yes"), late), step.effects.last())
        assertEquals(Effect.Converse(InputIntent.Command("yes"), late), next(next(standing, OfferEvent.TimedOut(1)).state, late).effects.last())

        val inTime = heard("Kestrel, yes", named = true, spokeAt = 7_900)
        assertEquals(Effect.Converse(InputIntent.Command(phrase), inTime), next(standing, inTime, now = 9_500).effects.last())

        assertEnded("the card's Ask after the deadline", next(standing, OfferEvent.Answered(1, ask = true), now = 8_000), OfferNote.TIMED_OUT)
        assertEnded("the card's Dismiss after the deadline", next(standing, OfferEvent.Answered(1, ask = false), now = 8_000), OfferNote.TIMED_OUT)
    }

    // Review m2 of plan 8G: at the deadline, the card and the bar's words go, so that no Ask stays without an offer
    // behind it; an answer that started in time may still finish until its own time has passed, and then the offer ends.
    @Test
    fun atTheDeadlineTheCardGoesAndOnlyAnAnswerThatStartedInTimeMayStillFinish() {
        val speaking = next(standing, Event.Speaking, now = 7_000).state

        val deadline = next(speaking, OfferEvent.TimedOut(1), now = 8_000)
        assertEquals(listOf(OfferEffect.Hide(1)), deadline.effects)
        assertEquals(Work.OFFERING, deadline.state.work)
        assertEnded("the card's Ask after the deadline", next(deadline.state, OfferEvent.Answered(1, ask = true), now = 8_100), OfferNote.TIMED_OUT)

        val yes = heard("Kestrel, yes", named = true, spokeAt = 7_000)
        assertEquals(Effect.Converse(InputIntent.Command(phrase), yes), next(deadline.state, yes, now = 9_000).effects.last())
        assertEnded("an unnamed yes after the deadline", next(deadline.state, heard("yes", spokeAt = 7_000), now = 9_000), OfferNote.TIMED_OUT)
        assertEnded("the answer's time", next(deadline.state, OfferEvent.AnswerEnded(1), now = 12_000), OfferNote.TIMED_OUT)
        assertEquals(Step(deadline.state), next(deadline.state, OfferEvent.AnswerEnded(2), now = 12_000))
    }

    @Test
    fun noTextFormShowsTheWords() {
        val routed = next(listening, heard(phrase)).state
        for (printed in listOf(standing.toString(), routed.toString(), offer.toString(), OfferEffect.ShowCard(offer).toString(), Feedback.Offer(offer, 8_000, OfferBar.ASK).toString())) {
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
