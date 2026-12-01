package dev.kestrel.app.orchestrator

import dev.kestrel.commands.CommandResult
import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.Outcome
import dev.kestrel.commands.WorkProfile
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.voice.listen.Recognition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OrchestratorTest {
    private val performed = mutableListOf<Effect>()
    private val errors = mutableListOf<Exception>()

    @Test
    fun anEventWhoseCheckFailsWhenItsTurnComesIsDroppedAndTheNextEventIsHandled() = runTest {
        var valid = true
        // The first effect makes the check false, as a turn-off makes the events of a closing session stale.
        val orchestrator = Orchestrator(backgroundScope, { performed += it; valid = false }, { errors += it })

        orchestrator.send(Event.Toggle)
        // The check is true now; it runs only when the event's turn comes, after the Toggle.
        orchestrator.send(Event.Heard("Kestrel, open the maps.", named = true)) { valid }
        orchestrator.send(Event.Heard("Kestrel, open the settings.", named = true))
        runCurrent()

        assertEquals(listOf(InputIntent.Command("open the settings.")), performed.filterIsInstance<Effect.Converse>().map { it.intent })
    }

    @Test
    fun theStepWatcherSeesEachEventWithTheStateBeforeItAndItsStep() = runTest {
        val seen = mutableListOf<Triple<Event, State, Step>>()
        val orchestrator = Orchestrator(
            backgroundScope,
            { performed += it },
            { errors += it },
            onStep = { event, before, step -> seen += Triple(event, before, step) },
        )
        val heard = Event.Heard("Scroll down.", named = false)

        orchestrator.send(Event.Toggle)
        orchestrator.send(heard)
        runCurrent()

        assertEquals(listOf(Event.Toggle, heard), seen.map { it.first })
        assertEquals(Mode.OFF, seen[0].second.mode)
        assertEquals(Mode.LISTENING, seen[1].second.mode)
        assertTrue(seen[1].third.effects.any { it is Effect.RunCommand })
        assertEquals(seen[1].third.state, orchestrator.state.value)
        assertEquals(emptyList<Exception>(), errors)
    }

    @Test
    fun appliesTheRulesToEachEventInTurn() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("Kestrel, open the settings.", named = true))
        runCurrent()

        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertEquals(
            listOf(
                Effect.Show(Feedback.ModeChanged(Mode.LISTENING)),
                Effect.EndOwnVoice,
                Effect.Show(Feedback.Heard("Kestrel, open the settings.")),
                Effect.Converse(InputIntent.Command("open the settings."), Event.Heard("Kestrel, open the settings.", named = true)),
            ),
            performed,
        )
        assertEquals(emptyList<Exception>(), errors)
    }

    @Test
    fun anUnansweredQuestionEndsFifteenSecondsAfterItWasSpoken() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })
        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("tap Send", named = false))
        orchestrator.send(Event.CommandAsks(1, "Which one?"))
        runCurrent()
        // The question took 5 s to say; the 15 s count from its end.
        advanceTimeBy(5_000)
        orchestrator.send(Event.SpeechEnded(Reply.Command(1, "Which one?"), spoken = true))
        runCurrent()

        advanceTimeBy(14_999)
        runCurrent()
        assertTrue(orchestrator.state.value.asking)
        advanceTimeBy(2)
        runCurrent()
        assertFalse(orchestrator.state.value.asking)
        assertEquals(Effect.AnswerCommand(1, null), performed.last())
    }

    @Test
    fun aCommandThatCannotStartEndsAsFailed() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { if (it is Effect.RunCommand) error("No runner") }, { errors += it })

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("tap Send", named = false))
        runCurrent()

        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertEquals(1, errors.size)
    }

    @Test
    fun aCommandThatCannotStartShowsWhyOnTheBar() = runTest {
        val orchestrator = Orchestrator(
            backgroundScope,
            { performed += it; if (it is Effect.RunCommand) error("No runner") },
            { errors += it },
            commandFailed = "The command failed.",
        )

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("tap Send", named = false))
        runCurrent()

        assertEquals(Effect.Show(Feedback.CommandText("The command failed.")), performed.last())
    }

    @Test
    fun theWaitAfterYesEndsAfterEightSeconds() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("Kestrel", named = true))
        runCurrent()
        assertEquals(Work.AWAITING_TASK, orchestrator.state.value.work)
        // The Orchestrator runs the timer itself.
        assertFalse(performed.any { it is Effect.WaitForTask })

        advanceTimeBy(7_999)
        runCurrent()
        assertEquals(Work.AWAITING_TASK, orchestrator.state.value.work)

        advanceTimeBy(2)
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
    }

    @Test
    fun aCommandInTimeEndsTheWait() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("Kestrel", named = true))
        runCurrent()
        advanceTimeBy(5_000)
        orchestrator.send(Event.Heard("Open the settings.", named = false))
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()

        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertTrue(Effect.Converse(InputIntent.Command("Open the settings."), Event.Heard("Open the settings.", named = false)) in performed)
    }

    @Test
    fun theNameAgainRestartsTheWait() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("Kestrel", named = true))
        runCurrent()
        advanceTimeBy(5_000)
        orchestrator.send(Event.SpeechEnded(Reply.Yes, spoken = true))
        orchestrator.send(Event.Heard("Kestrel", named = true))
        runCurrent()

        // The first wait would have ended at 8 s; the second one ends at 13 s.
        advanceTimeBy(7_000)
        runCurrent()
        assertEquals(Work.AWAITING_TASK, orchestrator.state.value.work)

        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
    }

    @Test
    fun theWaitCountsFromTheEndOfYesAndCoversAnAnswerThatHasStarted() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("Kestrel", named = true))
        runCurrent()
        advanceTimeBy(1_000)
        orchestrator.send(Event.SpeechEnded(Reply.Yes, spoken = true))
        runCurrent()

        // Counted from the transcript, the wait would end at 8 s; counted from the end of "Yes?", at 9 s.
        advanceTimeBy(7_500)
        runCurrent()
        assertEquals(Work.AWAITING_TASK, orchestrator.state.value.work)

        // The owner starts to answer at 8.5 s; the wait now ends at 43.5 s.
        orchestrator.send(Event.Speaking)
        runCurrent()
        advanceTimeBy(34_999)
        runCurrent()
        assertEquals(Work.AWAITING_TASK, orchestrator.state.value.work)

        advanceTimeBy(2)
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
    }

    @Test
    fun thirtySecondsWithoutSpeechPauseKestrel() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })

        orchestrator.send(Event.Options(WakeUpMode.RESUME, pauseAfterSilence = true, callCommands = false))
        orchestrator.send(Event.Toggle)
        runCurrent()
        // The Orchestrator runs the timer itself.
        assertFalse(performed.any { it is Effect.TimeSilence })
        advanceTimeBy(20_000)
        orchestrator.send(Event.Speaking)
        runCurrent()

        // Counted from the start, the pause would come at 30 s; counted from the speech, at 50 s.
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(Mode.LISTENING, orchestrator.state.value.mode)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(Mode.PAUSED, orchestrator.state.value.mode)
    }

    @Test
    fun anEffectThatFailsIsReportedAndTheNextOnesStillCount() = runTest {
        val shown = Effect.Show(Feedback.Heard("Kestrel, open the settings."))
        val orchestrator = Orchestrator(
            backgroundScope,
            { effect ->
                if (effect == shown) throw IllegalStateException("The feedback bar failed")
                performed += effect
            },
            { errors += it },
        )

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("Kestrel, open the settings.", named = true))
        runCurrent()

        assertEquals(listOf("The feedback bar failed"), errors.map { it.message })
        // The input comes after the failed effect in the same step.
        assertEquals(
            listOf(
                Effect.Show(Feedback.ModeChanged(Mode.LISTENING)),
                Effect.EndOwnVoice,
                Effect.Converse(InputIntent.Command("open the settings."), Event.Heard("Kestrel, open the settings.", named = true)),
            ),
            performed,
        )
    }

    @Test
    fun aStrayCancellationFromAnEffectIsReportedAndTheNextEventsStillCount() = runTest {
        val listening = Effect.Show(Feedback.ModeChanged(Mode.LISTENING))
        val orchestrator = Orchestrator(
            backgroundScope,
            { effect ->
                if (effect == listening) throw CancellationException("Not the Orchestrator's own")
                performed += effect
            },
            { errors += it },
        )

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("Kestrel, open the settings.", named = true))
        runCurrent()

        assertEquals(listOf("Not the Orchestrator's own"), errors.map { it.message })
        assertEquals(InputIntent.Command("open the settings."), (performed.last() as Effect.Converse).intent)
    }

    @Test
    fun aReplyOrAnInputThatCannotStartDoesNotLeaveKestrelWaitingForIt() = runTest {
        val orchestrator = Orchestrator(
            backgroundScope,
            { effect ->
                if (effect is Effect.Say || effect is Effect.Converse) throw IllegalStateException("No voice")
                performed += effect
            },
            { errors += it },
        )

        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Heard("Kestrel", named = true))
        runCurrent()
        // "Yes?" could not be spoken, so Kestrel waits for the task and holds the answer.
        assertEquals(Recognition.ANSWER, orchestrator.state.value.recognition)

        orchestrator.send(Event.Heard("Open the settings.", named = false))
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertEquals(2, errors.size)
    }

    // Design 6.6 of sub-project 7: the end that the Orchestrator sends for a final reply that never started is that
    // reply's own, so it lets the reply go at once, although another speech still plays, and no window opens after it.
    @Test
    fun aFinalReplyThatCannotStartEndsAsItsOwnUnspokenEnd() = runTest {
        val orchestrator = Orchestrator(
            backgroundScope,
            { effect ->
                if ((effect as? Effect.Say)?.reply is Reply.Channel) throw IllegalStateException("No voice")
                performed += effect
            },
            { errors += it },
        )
        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.ConversationChanged(VoiceView(open = true)))
        orchestrator.send(Event.ChannelAsks(4, "Switch to it?", QuestionKind.SWITCH))
        orchestrator.send(Event.ChannelWithdraws(4))
        orchestrator.send(Event.ChannelSays(1, "Switched.", arrival = 1, final = true))
        runCurrent()
        assertEquals(1, errors.size)
        assertTrue(Effect.NoFollowUp(1) in performed)
        assertEquals(1, orchestrator.state.value.speeches)

        orchestrator.send(Event.SpeechEnded(Reply.Question(4, "Switch to it?"), spoken = false))
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertEquals(0, orchestrator.state.value.speeches)
    }

    @Test
    fun theConversationsQuestionEndsInSilenceAfterItsWaitUnlessItEndedOnItsCard() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })
        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.ChannelAsks(4, "Which account?", QuestionKind.FREE))
        orchestrator.send(Event.SpeechEnded(Reply.Question(4, "Which account?"), spoken = true))
        runCurrent()
        advanceTimeBy(14_999)
        runCurrent()
        assertFalse(performed.any { it is Effect.Converse })
        advanceTimeBy(2)
        runCurrent()
        assertEquals(Effect.Converse(InputIntent.Answer(ChannelAnswer.Silence, question = 4)), performed.last())

        // The question ended on its card, and the voice channel withdrew it: its wait stops.
        orchestrator.send(Event.ChannelAsks(5, "Which account?", QuestionKind.FREE))
        orchestrator.send(Event.SpeechEnded(Reply.Question(5, "Which account?"), spoken = true))
        orchestrator.send(Event.ChannelWithdraws(5))
        runCurrent()
        advanceTimeBy(36_000)
        runCurrent()
        assertEquals(1, performed.count { it is Effect.Converse })
        assertEquals(emptyList<Exception>(), errors)
    }

    @Test
    fun theFollowUpWindowEndsAfterItsLengthUnlessAnUtteranceStartedInIt() = runTest {
        val orchestrator = Orchestrator(backgroundScope, { performed += it }, { errors += it })
        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.ConversationChanged(VoiceView(open = true)))
        orchestrator.send(Event.FollowUpLength(4_000))
        orchestrator.send(Event.ChannelSays(1, "Done.", arrival = 1, final = true))
        orchestrator.send(Event.SpeechEnded(Reply.Channel(1, "Done."), spoken = true))
        runCurrent()
        assertEquals(Work.FOLLOWING_UP, orchestrator.state.value.work)
        advanceTimeBy(4_001)
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)

        // An utterance that started inside the window gets the time to end and to be transcribed.
        orchestrator.send(Event.ChannelSays(2, "Done.", arrival = 1, final = true))
        orchestrator.send(Event.SpeechEnded(Reply.Channel(2, "Done."), spoken = true))
        orchestrator.send(Event.Speaking)
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(Work.FOLLOWING_UP, orchestrator.state.value.work)
        advanceTimeBy(25_001)
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertEquals(emptyList<Exception>(), errors)
    }

    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    // Shows an offer through [orchestrator], as Listening reports it shown.
    private fun TestScope.offer(orchestrator: Orchestrator) {
        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Apps(InstalledApps(listOf(App("Gmail")), WorkProfile.ABSENT)))
        orchestrator.send(Event.Heard("Open Gmail and find emails from Turkish Airlines", named = false))
        runCurrent()
        orchestrator.send(Event.CommandEnded(orchestrator.state.value.command, CommandResult(Outcome.IGNORED)))
        runCurrent()
        orchestrator.send(OfferEvent.Shown(checkNotNull(orchestrator.state.value.offer).number))
        runCurrent()
        assertEquals(Work.OFFERING, orchestrator.state.value.work)
    }

    // Design spec, section 22.7.2: the offer ends 8 s after it showed, even when an utterance started in its time finishes
    // as an unnamed "yes"; the pause after its end lasts 10 s.
    @Test
    fun anOfferEndsEightSecondsAfterItShowedWhateverIsHeardAndItsPauseTenSecondsLater() = runTest {
        val orchestrator = Orchestrator(
            backgroundScope, { performed += it }, { errors += it },
            reader = EventReader(clock = { testScheduler.currentTime }),
        )
        offer(orchestrator)

        advanceTimeBy(3_000)
        orchestrator.send(Event.Speaking)
        runCurrent()
        advanceTimeBy(1_000)
        orchestrator.send(Event.Heard("yes", named = false))
        runCurrent()
        assertTrue(Effect.Show(Feedback.Offer(checkNotNull(orchestrator.state.value.offer), 4_000, OfferBar.NEEDS_NAME)) in performed)

        advanceTimeBy(3_998)
        runCurrent()
        assertEquals(Work.OFFERING, orchestrator.state.value.work)
        advanceTimeBy(3)
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertTrue(OfferEffect.Note(OfferNote.TIMED_OUT) in performed)
        assertEquals(1, orchestrator.state.value.offerPause)

        advanceTimeBy(10_001)
        runCurrent()
        assertNull(orchestrator.state.value.offerPause)
    }

    // Review m2 of plan 8G: at the deadline the card goes, while an utterance that started in time keeps the offer for the
    // time to finish and transcribe it, from its start; then the offer ends as timed out.
    @Test
    fun atTheDeadlineTheCardGoesAndAnAnswerThatStartedInTimeHasItsOwnTime() = runTest {
        val orchestrator = Orchestrator(
            backgroundScope, { performed += it }, { errors += it },
            answerMillis = 5_000,
            reader = EventReader(clock = { testScheduler.currentTime }),
        )
        offer(orchestrator)
        val number = checkNotNull(orchestrator.state.value.offer).number

        advanceTimeBy(7_000)
        orchestrator.send(Event.Speaking)
        runCurrent()
        advanceTimeBy(1_001)
        runCurrent()
        assertTrue(OfferEffect.Hide(number) in performed)
        assertEquals(Work.OFFERING, orchestrator.state.value.work)
        assertFalse(performed.any { it is OfferEffect.Note && it.note == OfferNote.TIMED_OUT })

        advanceTimeBy(4_000)
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertTrue(OfferEffect.Note(OfferNote.TIMED_OUT) in performed)
        assertEquals(emptyList<Exception>(), errors)
    }

    // Section 22.7.2: AppGraph sends every settled screen, and the rules read what has the focus for one only while an offer
    // stands, so that a settled screen without an offer costs no read.
    @Test
    fun aSettledScreenWithoutAnOfferReadsNoFocus() = runTest {
        var reads = 0
        val orchestrator = Orchestrator(
            backgroundScope, { performed += it }, { errors += it },
            reader = EventReader(focus = { reads++; InputFocus.NONE }),
        )
        orchestrator.send(Event.Toggle)
        runCurrent()
        val before = orchestrator.state.value

        orchestrator.send(Event.ScreenSettled)
        runCurrent()

        assertEquals(0, reads)
        assertEquals(before, orchestrator.state.value)
    }

    // Design spec, section 22.7.2: each event reads what has the focus at most once, however many rules of its step need
    // it, so that the route, the show and the check after the step see one focus; an event whose step needs none reads none.
    @Test
    fun eachEventReadsTheFocusAtMostOnce() = runTest {
        var reads = 0
        val orchestrator = Orchestrator(
            backgroundScope, { performed += it }, { errors += it },
            reader = EventReader(focus = { reads++; InputFocus.NONE }),
        )
        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Apps(InstalledApps(listOf(App("Gmail")), WorkProfile.ABSENT)))
        runCurrent()
        assertEquals(0, reads)

        orchestrator.send(Event.Heard("Open Gmail and find emails from Turkish Airlines", named = false))
        runCurrent()
        assertEquals(1, reads)
        // The show checks the exclusions, and the check after the step reads them again for the offer that now stands.
        orchestrator.send(Event.CommandEnded(orchestrator.state.value.command, CommandResult(Outcome.IGNORED)))
        runCurrent()
        assertEquals(Work.OFFERING, orchestrator.state.value.work)
        assertEquals(2, reads)
    }
}
