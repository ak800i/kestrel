package dev.kestrel.app.conversation

import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.listen.VoicePath
import dev.kestrel.app.phone.ScreenReading
import dev.kestrel.app.phone.ScreenStatus
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.channel.AnswerGate
import dev.kestrel.conversation.channel.CardAnswer
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.ChannelQuestion
import dev.kestrel.conversation.channel.HandOverAnswer
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.context.SteeringMessage
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.TaskOutcome
import dev.kestrel.safety.Category
import dev.kestrel.safety.Confirmation
import dev.kestrel.safety.ConfirmationBuilder
import dev.kestrel.safety.HandOver
import dev.kestrel.safety.HandOverKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The conversation's voice (design 11 of sub-project 7; design D2, D14, D15 and D32 items 17 and 18 of sub-project 5). */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceChannelTest {
    private val voice = FakeVoice()
    private val support = FakeSupport()
    private var taps = 0L

    private val offSpoken = mutableListOf<String>()
    private val offAsked = mutableListOf<Long>()
    private var offStops = 0
    private var offEnds = 0
    private var offHeld: CompletableDeferred<Unit>? = null
    private var offLoaded = true
    private var mayTalk = true
    private var inHeadset = false
    private val offRules = mutableListOf<() -> Boolean>()
    private val offVoice = object : OffVoice {
        override val stops: Long get() = offStops.toLong()

        // As AppOffVoice: words that a stop came after are never spoken.
        override fun mark(asked: Long) = OwnVoiceMark(asked, offEnds.toLong())

        // As AppOffVoice: a switch of voice after the mark gives the words back for the voice session.
        override suspend fun speak(text: String, mark: OwnVoiceMark, may: () -> Boolean): Boolean {
            offAsked += mark.stops
            offRules += may
            if (mark.stops != stops) return true
            if (mark.switches != offEnds.toLong()) return false
            offSpoken += text
            offHeld?.await()
            return true
        }

        // As AppOffVoice: a voice that is not loaded drops the words.
        override suspend fun speakNow(text: String, mark: OwnVoiceMark) {
            if (offLoaded) speak(text, mark)
        }

        override fun stop() {
            offStops++
        }

        // As AppOffVoice: turning Kestrel on ends the words that it speaks now.
        override fun endSpeech() {
            offEnds++
            offHeld?.complete(Unit)
        }
    }

    // The voice's cards go through the real desk, which numbers each tap with the next of the owner's inputs.
    private fun TestScope.channel(): VoiceChannel {
        val desk = CardDesk(support, backgroundScope, { _, error -> throw error }, inputIds = { ++taps })
        return VoiceChannel(voice, support, desk, support, support, support, offVoice, { mayTalk }, { inHeadset }, audioSettleMillis = AUDIO_SETTLE_MILLIS)
    }

    // As the engine: it hands each output over as it emits it ([VoiceChannel.take]), and shows them one after another.
    private fun TestScope.emitted(channel: VoiceChannel, vararg outputs: ChannelOutput): Job {
        val slots = outputs.map { it to channel.take() }
        return launch { for ((output, slot) in slots) slot.show(output) }
    }

    @Test
    fun kestrelsWordsAndItsFinalReplyAreSpokenAndShownWordsOnlyShown() = runTest {
        val channel = channel()
        channel.show(ChannelOutput.Said("Android gave Kestrel only the photos that you selected."))
        channel.show(ChannelOutput.Report(3, "Done."))
        channel.show(ChannelOutput.Shown("Got it."))

        assertEquals(listOf("Android gave Kestrel only the photos that you selected.", "Done."), voice.said)
        // Only the final reply opens the follow-up window (design 6.6 of sub-project 7).
        assertEquals(listOf(false, true), voice.finals)
        assertEquals(listOf("Got it."), voice.shown)
    }

    // Spec 8.4: the sound of a task that is done never goes with one that failed, was stopped or was not checked.
    @Test
    fun onlyTheReportOfATaskThatIsDoneIsMarkedAsDone() = runTest {
        val channel = channel()
        for (outcome in TaskOutcome.entries) channel.show(ChannelOutput.Report(3, "$outcome", outcome))
        channel.show(ChannelOutput.Report(4, "Kestrel's own request"))

        assertEquals(listOf("DONE"), voice.doneReports)
    }

    // Spec 8.4: on the lock screen only a headset gets a task's end, by the voice that fits, and only while it stays connected.
    @Test
    fun aTasksEndOnTheLockScreenIsSaidOnlyInAHeadset() = runTest {
        val channel = channel()
        val spoken = ChannelOutput.WhileLocked(TaskOutcome.DONE)
        voice.turnOn()
        channel.show(spoken)
        assertTrue(voice.said.isEmpty() && voice.shown.isEmpty())

        inHeadset = true
        channel.show(spoken)
        assertEquals(listOf("The task is done. Unlock the phone to hear more."), voice.said)
        assertEquals(voice.said, voice.doneReports)
        assertEquals(listOf(false), voice.finals)
        inHeadset = false
        assertFalse(voice.rules.single()())

        inHeadset = true
        channel.show(ChannelOutput.WhileLocked(outcome = null))
        assertEquals("The task is waiting. Unlock the phone to go on.", voice.said.last())
        assertEquals("no sound of a task that is done", 1, voice.doneReports.size)
    }

    @Test
    fun aTypedTasksEndOnTheLockScreenIsSaidByKestrelsOwnVoiceWhileItIsOff() = runTest {
        inHeadset = true
        channel().show(ChannelOutput.WhileLocked(TaskOutcome.COULD_NOT, typedCopy = true))

        assertEquals(listOf("I couldn't do the task. Unlock the phone to hear more."), offSpoken)
        assertTrue(voice.said.isEmpty())
        inHeadset = false
        assertFalse(offRules.single()())
    }

    // Spec 22.2.5: Kestrel speaks its Markdown words without their marks, a link by its words.
    @Test
    fun kestrelSpeaksItsMarkdownWordsWithoutTheMarks() = runTest {
        val channel = channel()
        channel.show(ChannelOutput.Said("**On it.** See [the menu](https://example.com/menu)."))
        channel.show(ChannelOutput.Report(3, "Mila wrote: `Ambar` at *8*."))

        assertEquals(listOf("On it. See the menu.", "Mila wrote: Ambar at 8."), voice.said)
    }

    // Spec 22.2.5: words that are only shown, such as the model's final reply while Kestrel's voice is off, reach the bar
    // without their marks too.
    @Test
    fun shownMarkdownWordsReachTheBarWithoutTheirMarks() = runTest {
        channel().show(ChannelOutput.Shown("**Done.** See [the menu](https://example.com/menu)."))

        assertEquals(listOf("Done. See the menu."), voice.shown)
    }

    // Spec 8.4: what a listener can't use is not said, and the owner's yes is asked for the exact words.
    @Test
    fun kestrelSaysNoAddressAndNoElementNumberButReadsAConfirmationAsItIs() = runTest {
        val channel = channel()
        channel.show(ChannelOutput.Report(3, "Saved https://example.com/menu in Notes [12]."))
        assertEquals(listOf("Saved a link in Notes."), voice.said)

        val asking = async { channel.ask(ChannelQuestion(5, "Send it?", QuestionKind.CONFIRM, "Send to Mila: 'https://example.com/menu (step 4)'?", confirmation = sending())) }
        runCurrent()
        assertEquals("Send to Mila: 'https://example.com/menu (step 4)'? Say confirm or cancel.", voice.asked.single().text)
        asking.cancel()
    }

    // Spec 12.4: the spoken copy of a typed question names only the ways of answering that work when it is said.
    @Test
    fun aTypedQuestionsCopySaysToTapWhileNothingListensAndToSpeakWhileKestrelDoes() = runTest {
        val channel = channel()
        val copy = ChannelOutput.Said("Send it to Mila?", typedCopy = true, question = 5, questionKind = QuestionKind.CONFIRM)

        channel.show(copy)
        assertEquals(listOf("Send it to Mila? Tap Confirm or Cancel, or tap Speak to answer aloud."), offSpoken)

        voice.turnOn()
        channel.show(copy)
        assertEquals(listOf("Send it to Mila? Say confirm or cancel."), voice.said)
    }

    // Spec 8.9: progress is said at once or never, by the voice that fits, and never in a spoken conversation without a voice.
    @Test
    fun progressIsSaidOnlyWhenNothingElseIsSpoken() = runTest {
        val channel = channel()
        channel.narrate("Opening Keep", typed = false)
        assertTrue(voice.said.isEmpty() && offSpoken.isEmpty())
        channel.narrate("Opening Keep", typed = true)
        assertEquals(listOf("Opening Keep"), offSpoken)

        voice.turnOn()
        voice.holds = true
        val reply = launch { channel.show(ChannelOutput.Said("One moment.")) }
        runCurrent()
        channel.narrate("Opening the note", typed = false)
        assertEquals(listOf("One moment."), voice.said)
        voice.ends.removeFirst().complete(Unit)
        runCurrent()
        assertTrue(reply.isCompleted)

        voice.holds = false
        channel.narrate("Pasting the text into Keep", typed = false)
        assertEquals(listOf("One moment.", "Pasting the text into Keep"), voice.said)

        voice.phase.value = SessionPhase.LOADING
        channel.narrate("Saving the note", typed = false)
        assertEquals(2, voice.said.size)
    }

    // Spec 8.9: a voice that still has to load would say the line late and hold up a question's spoken copy.
    @Test
    fun progressNeverWaitsForAVoiceToLoad() = runTest {
        offLoaded = false
        val channel = channel()
        channel.narrate("Opening Keep", typed = true)

        channel.show(ChannelOutput.Said("Which one?", typedCopy = true, question = 5, questionKind = QuestionKind.FREE))

        assertEquals(1, offSpoken.size)
        assertTrue(offSpoken.single().startsWith("Which one?"))
    }

    // Spec 8.9: the task stopped while its progress played: the speech ends, and the next words don't wait for it.
    @Test
    fun aCancelledNarrationEndsItsSpeechAndLetsTheNextWordsPlay() = runTest {
        val channel = channel()
        voice.turnOn()
        voice.holds = true
        val narration = launch { channel.narrate("Opening Keep", typed = false) }
        runCurrent()
        val report = launch { channel.show(ChannelOutput.Report(3, "Done.")) }
        runCurrent()
        assertEquals(listOf("Opening Keep"), voice.said)

        narration.cancel()
        runCurrent()

        assertEquals(1, voice.narrationsCut)
        assertEquals(listOf("Opening Keep", "Done."), voice.said)
        report.cancel()
    }

    // Spec 8.4: the phone can go silent, lose its headset or get a call while the words wait for their turn or for a voice.
    @Test
    fun whatKestrelSaysUnaskedReadsThePhonesSilenceRightBeforeItPlays() = runTest {
        val channel = channel()
        voice.turnOn()
        voice.phase.value = SessionPhase.LOADING
        val copy = launch { channel.show(ChannelOutput.Said("Done.", typedCopy = true)) }
        runCurrent()
        assertTrue(voice.said.isEmpty())

        mayTalk = false
        voice.phase.value = SessionPhase.READY
        runCurrent()
        assertTrue(copy.isCompleted)
        channel.narrate("Opening Keep", typed = true)
        assertTrue(voice.said.isEmpty())

        // The owner spoke to Kestrel, so it answers him aloud.
        channel.show(ChannelOutput.Report(3, "Done."))
        assertEquals(listOf("Done."), voice.said)
    }

    // Spec 12.4: a typed send's spoken copy passes the same guard as the voice's own question before its question takes a
    // spoken answer, and its words say which way of answering counts.
    @Test
    fun aTypedSendsCopyTakesASpokenAnswerOnlyOnceNoOtherAppsAudioPlays() = runTest {
        val channel = channel()
        voice.turnOn()
        val copy = ChannelOutput.Said("Send it to Mila?", typedCopy = true, question = 5, questionKind = QuestionKind.CONFIRM)

        channel.show(copy)
        assertEquals("Send it to Mila? Say confirm or cancel.", voice.said.last())
        assertEquals(listOf(5), voice.cleared)

        support.playing = true
        support.pauseStops = false
        launch { channel.show(copy.copy(question = 6)) }
        afterTheAudioSettled()
        assertEquals("Send it to Mila? Tap Confirm or Cancel.", voice.said.last())
        assertEquals(listOf(5), voice.cleared)

        support.pauseStops = true
        launch { channel.show(copy.copy(question = 7)) }
        afterTheAudioSettled()
        assertEquals("${VoiceChannel.AUDIO_PAUSED} Send it to Mila? Say confirm or cancel.", voice.said.last())
        assertEquals(listOf(5, 7), voice.cleared)
    }

    // The engine says "I got 'X' too late" at once, also while a goal's final words still play (plan 7B): each spoken
    // output waits until the one before it has ended, in the order in which they came.
    @Test
    fun spokenOutputsPlayOneAfterAnotherInTheOrderInWhichTheyCame() = runTest {
        val channel = channel()
        val tooLate = ConversationTexts.cameTooLate(SteeringMessage.of("and to Ana", InputChannel.VOICE))
        voice.holds = true
        val report = async { channel.show(ChannelOutput.Report(3, "Done.")) }
        runCurrent()
        val late = async { channel.show(ChannelOutput.Said(tooLate)) }
        runCurrent()
        assertEquals(listOf("Done."), voice.said)

        voice.ends.removeFirst().complete(Unit)
        runCurrent()
        assertTrue(report.isCompleted)
        assertEquals(listOf("Done.", tooLate), voice.said)
        assertFalse(late.isCompleted)

        voice.ends.removeFirst().complete(Unit)
        runCurrent()
        assertTrue(late.isCompleted)
    }

    // Decision 10: a stop ends Kestrel's speech at once, also the spoken outputs that wait for their turn in the engine,
    // such as the "too late" sentence behind a goal's final words; only the outputs that come after the stop play.
    @Test
    fun aStopDropsTheSpokenOutputsThatWaitAndOnlyLaterOnesPlay() = runTest {
        val channel = channel()
        val tooLate = ConversationTexts.cameTooLate(SteeringMessage.of("and to Ana", InputChannel.VOICE))
        voice.holds = true
        val shown = emitted(channel, ChannelOutput.Report(3, "Done."), ChannelOutput.Said(tooLate))
        runCurrent()

        voice.stop()
        runCurrent()
        assertTrue(shown.isCompleted)
        assertEquals(listOf("Done."), voice.said)

        val after = emitted(channel, ChannelOutput.Said("Stopped."))
        runCurrent()
        assertEquals(listOf("Done.", "Stopped."), voice.said)
        voice.ends.removeFirst().complete(Unit)
        runCurrent()
        assertTrue(after.isCompleted)
    }

    // Decision 10: outputs that the engine emits after a stop all play.
    @Test
    fun outputsThatCameAfterAStopAllPlay() = runTest {
        val channel = channel()
        channel.stopSpeech()
        emitted(channel, ChannelOutput.Said("One."), ChannelOutput.Report(3, "Two."))
        runCurrent()

        assertEquals(listOf("One.", "Two."), voice.said)
    }

    // Spec 22.2.5: the model's question is spoken without its Markdown marks.
    @Test
    fun theModelsQuestionIsSpokenWithoutItsMarks() = runTest {
        val channel = channel()
        val asking = async { channel.ask(ChannelQuestion(5, "Is **it** for `Mila`?", QuestionKind.YES_NO)) }
        runCurrent()

        assertEquals("Is it for Mila?", voice.asked.single().text)
        asking.cancel()
    }

    // Spec 12.4: the yes authorizes exactly these words, so a link's address, which the marks would hide, is shown and said.
    @Test
    fun aConfirmationIsSpokenAndCardedLiterally() = runTest {
        val channel = channel()
        val words = "Send to Mila: '[our menu](https://other.example/pay) **now**'?"
        val asking = async { channel.ask(ChannelQuestion(5, words, QuestionKind.CONFIRM, words, confirmation = sending())) }
        runCurrent()

        assertEquals("$words Say confirm or cancel.", voice.asked.single().text)
        assertEquals(words, support.cards.single().text)
        asking.cancel()

        channel.show(ChannelOutput.Said(words, typedCopy = true, question = 6, questionKind = QuestionKind.CONFIRM))
        assertTrue(offSpoken.single().startsWith(words))
    }

    // D44 (review round 2): a memory question is spoken as it is written, never shortened by the Markdown rule.
    @Test
    fun aMemoryQuestionIsSpokenLiterally() = runTest {
        val channel = channel()
        val asking = async { channel.ask(ChannelQuestion(4, MEMORY_QUESTION, QuestionKind.MEMORY)) }
        runCurrent()

        assertEquals(listOf(Asked(4, MEMORY_QUESTION, QuestionKind.MEMORY, voice = true)), voice.asked)
        asking.cancel()
    }

    @Test
    fun aQuestionIsAskedWheneverAVoiceSessionOpensAndLetsTheBarGoOnceWithdrawn() = runTest {
        val channel = channel()
        val asking = async { channel.ask(ChannelQuestion(4, "Which account?", QuestionKind.FREE)) }
        runCurrent()
        assertEquals(listOf(Asked(4, "Which account?", QuestionKind.FREE, voice = true)), voice.asked)

        // Kestrel turned off and on again: the question is spoken again once a session's engines have all loaded.
        voice.phase.value = SessionPhase.CLOSED
        runCurrent()
        voice.phase.value = SessionPhase.READY
        runCurrent()
        assertEquals(2, voice.asked.size)
        assertFalse(asking.isCompleted)
        assertEquals(0, support.releases)

        // The spoken answer reaches the conversation as an input, which then withdraws the question: the voice's answer
        // wait ends.
        asking.cancel()
        runCurrent()
        assertEquals(1, support.releases)
        assertEquals(listOf(4), voice.withdrawn)
    }

    @Test
    fun aConfirmationShowsItsCardWhileKestrelSpeaksAndTheCardAnswersIt() = runTest {
        val channel = channel()
        val confirmation = sending()
        val asking = async { channel.ask(ChannelQuestion(5, confirmation.question, QuestionKind.CONFIRM, confirmation.spoken, confirmation = confirmation)) }
        runCurrent()
        assertEquals(listOf(Asked(5, "Send it to Mila? Say confirm or cancel.", QuestionKind.CONFIRM, voice = true)), voice.asked)
        assertEquals(listOf(OwnerCard(5, "Send it to Mila?", listOf(CardChoice.Confirm, CardChoice.Cancel), question = 5, kind = QuestionKind.CONFIRM)), support.cards)

        support.tap(CardChoice.Confirm)
        runCurrent()
        // The card's answer carries the number of the owner's tap, which the desk took (plan 7F).
        assertEquals(CardAnswer(ChannelAnswer.Yes, act = 1), asking.await())
        assertEquals(1, support.releases)
    }

    @Test
    fun anotherAppsAudioLeavesOnlyTheCardUnlessKestrelPausedIt() = runTest {
        val channel = channel()
        val confirmation = sending()
        val question = ChannelQuestion(5, confirmation.question, QuestionKind.CONFIRM, confirmation.spoken, confirmation = confirmation)

        // The audio goes on although Kestrel pressed pause: only the card's button counts.
        support.playing = true
        support.pauseStops = false
        val cardOnly = async { channel.ask(question) }
        afterTheAudioSettled()
        assertEquals(Asked(5, "Send it to Mila? Tap Confirm or Cancel.", QuestionKind.CONFIRM, voice = false), voice.asked.last())
        support.tap(CardChoice.Cancel)
        assertEquals(CardAnswer(ChannelAnswer.No, act = 1), cardOnly.await())

        // Kestrel paused it: the voice counts again, and Kestrel says so first.
        support.pauseStops = true
        val voiced = async { channel.ask(question) }
        afterTheAudioSettled()
        assertEquals(Asked(5, "${VoiceChannel.AUDIO_PAUSED} Send it to Mila? Say confirm or cancel.", QuestionKind.CONFIRM, voice = true), voice.asked.last())
        voiced.cancel()

        // The screenshot question does the same.
        support.playing = true
        val screenshot = async { channel.ask(ChannelQuestion(6, "May I take a screenshot?", QuestionKind.SCREENSHOT)) }
        afterTheAudioSettled()
        assertEquals(Asked(6, "${VoiceChannel.AUDIO_PAUSED} May I take a screenshot?", QuestionKind.SCREENSHOT, voice = true), voice.asked.last())
        assertEquals(3, support.cards.size)
        screenshot.cancel()
    }

    // Spec 12.4: "Delete the history?" deletes as a send sends, so a video's "yes" must not answer it.
    @Test
    fun deletingTheHistoryWhileAudioPlaysLeavesOnlyItsCard() = runTest {
        val channel = channel()
        support.playing = true
        support.pauseStops = false

        val asking = async { channel.ask(ChannelQuestion(5, "Delete the history?", QuestionKind.DELETE_HISTORY)) }
        afterTheAudioSettled()

        assertEquals(Asked(5, "Delete the history? Tap Yes or No.", QuestionKind.DELETE_HISTORY, voice = false), voice.asked.single())
        support.tap(CardChoice.Yes)
        assertEquals(ChannelAnswer.Yes, asking.await().answer)
    }

    // Spec 12.4: a yes authorizes only what the owner heard.
    @Test
    fun aMessageThatIsTooLongToReadOutIsAnsweredOnlyOnTheCard() = runTest {
        val channel = channel()
        voice.turnOn()
        val message = "word ".repeat(60).trim()
        val body = "Send to Mila on Viber: '$message'?"
        val confirmation = sending().copy(question = body, spoken = ConfirmationBuilder.spoken("", body, message))
        val question = ChannelQuestion(5, confirmation.question, QuestionKind.CONFIRM, confirmation.spoken, confirmation = confirmation)

        val asking = async { channel.ask(question) }
        runCurrent()
        assertFalse(voice.asked.single().voice)
        assertTrue(voice.asked.single().text, voice.asked.single().text.endsWith("It's too long to read out; please look at the screen."))
        assertEquals(body, support.cards.single().text)
        asking.cancel()

        channel.show(ChannelOutput.Said(confirmation.spoken, typedCopy = true, question = 6, questionKind = QuestionKind.CONFIRM, cardOnly = question.cardOnly))
        assertTrue(voice.said.single().endsWith("It's too long to read out; please look at the screen."))
        assertTrue(voice.cleared.isEmpty())
    }

    // Spec 12.4: the voice can't say the name, so the owner hears that he must look at the card.
    @Test
    fun aSpokenCopyThatLeftAPartOutSendsTheOwnerToTheCard() = runTest {
        val channel = channel()
        voice.turnOn()
        val words = "Send to \u738b\u5c0f\u660e: 'Hi'?"
        voice.leavesOut += "$words Say confirm or cancel."

        channel.show(ChannelOutput.Said(words, typedCopy = true, question = 5, questionKind = QuestionKind.CONFIRM))

        assertEquals(listOf("$words Say confirm or cancel.", "Part of it can't be read out; please look at the screen."), voice.said)
        assertEquals(listOf<Int?>(5, 5), voice.questions)
    }

    // Spec 8.4: the headset goes while the guard waits for the other app's audio to stop.
    @Test
    fun aHeadsetThatGoesDuringTheGuardsWaitLeavesTheQuestionUnspoken() = runTest {
        val channel = channel()
        voice.turnOn()
        support.playing = true
        val showing = launch { channel.show(ChannelOutput.Said("Send it to Mila?", typedCopy = true, question = 5, questionKind = QuestionKind.CONFIRM)) }
        runCurrent()

        mayTalk = false
        afterTheAudioSettled()

        assertTrue(showing.isCompleted)
        assertTrue(voice.said.isEmpty())
    }

    // Spec 8.4: the player reads the rule again right before the words play, and an answer to the owner's voice always plays.
    @Test
    fun theSoundsRuleGoesWithWhatKestrelSaysUnasked() = runTest {
        val channel = channel()
        voice.turnOn()
        channel.show(ChannelOutput.Said("Done.", typedCopy = true))
        channel.narrate("Opening Keep", typed = false)
        channel.show(ChannelOutput.Said("Done."))

        mayTalk = false

        assertEquals(listOf(false, false, true), voice.rules.map { it() })
    }

    @Test
    fun aHandOverSaysItsSentenceOpensItsPageAndEndsByItselfOnlyForItsKind() = runTest {
        val channel = channel()
        val handing = async { channel.handOver(HandOver.of(HandOverKind.ACCESS)) }
        runCurrent()
        assertEquals(listOf(HandOver.of(HandOverKind.ACCESS).text), voice.handOvers)
        assertEquals(listOf(HandOverKind.ACCESS), support.opened)
        assertFalse(handing.isCompleted)

        support.endedByItself.complete(Unit)
        assertEquals(HandOverAnswer(HandOverEnd.DONE_BY_ITSELF, act = null), handing.await())
        assertEquals(1, support.releases)
    }

    @Test
    fun kestrelsOwnPermissionSaysWhyAndAndroidsDialogAnswersIt() = runTest {
        val channel = channel()
        support.android = PermissionEnd.PARTLY

        val end = channel.askPermission(listOf("android.permission.READ_CONTACTS"), "I need your contacts to find Mila.")

        assertEquals(PermissionEnd.PARTLY, end)
        assertEquals(listOf("I need your contacts to find Mila."), voice.handOvers)
        assertEquals(listOf(listOf("android.permission.READ_CONTACTS")), support.asked)
        assertEquals(1, support.releases)
    }

    @Test
    fun leavingKestrelsOwnScreenWaitsAtMostThreeSeconds() = runTest {
        val channel = channel()
        support.kestrelPolls = 2
        assertTrue(channel.leaveKestrel())

        support.kestrelPolls = Int.MAX_VALUE
        val start = currentTime
        assertFalse(channel.leaveKestrel())
        assertEquals(OwnerPort.KESTREL_LEAVE_MILLIS, currentTime - start)
    }

    // Design 11 of sub-project 7: Kestrel's own voice speaks only a typed conversation's words, and only while Kestrel is
    // off at their turn; a spoken conversation's words go to the voice session, whose Rules only show them while Kestrel is
    // off (plan 7F).
    @Test
    fun onlyATypedConversationsWordsWhileKestrelIsOffAreSpokenByItsOwnVoice() = runTest {
        val channel = channel()
        channel.show(ChannelOutput.Said("Done.", typedCopy = true))
        assertEquals(listOf("Done."), offSpoken)
        assertTrue(voice.said.isEmpty())

        channel.show(ChannelOutput.Said("Sent."))
        assertEquals(listOf("Sent."), voice.said)
        voice.turnOn()
        channel.show(ChannelOutput.Said("Opened.", typedCopy = true))
        assertEquals(listOf("Sent.", "Opened."), voice.said)
        assertEquals(1, offSpoken.size)
    }

    // Plan 7F: the channel takes the own voice's mark before it reads whether Kestrel is on, so that a switch of voice
    // between the two reads gives the words to the voice session, and never lets both voices speak.
    @Test
    fun aSwitchOfVoiceBetweenTheChannelsReadsGivesTheWordsToTheSession() = runTest {
        val channel = channel()
        voice.afterRead = {
            voice.afterRead = {}
            voice.turnOn()
        }

        channel.show(ChannelOutput.Said("Done.", typedCopy = true))

        assertEquals(emptyList<String>(), offSpoken)
        assertEquals(listOf("Done."), voice.said)
    }

    // Plan 7F: the owner's Stop on the screen or on the notification is the same stop as a spoken one: the voice session's
    // speech stops, Kestrel's own voice stops, and the words that wait are not spoken.
    @Test
    fun aStopStopsKestrelsSpeechAndDropsItsWaitingWords() = runTest {
        val channel = channel()
        val held = CompletableDeferred<Unit>()
        offHeld = held
        emitted(channel, ChannelOutput.Said("One.", typedCopy = true), ChannelOutput.Said("Two.", typedCopy = true))
        runCurrent()

        channel.stopSpeech()
        held.complete(Unit)
        runCurrent()

        assertEquals(listOf("One."), offSpoken)
        assertEquals(1, offStops)
        assertEquals(listOf("came 1", "came 2", "stop"), voice.order)
    }

    // Plan 7F: turning Kestrel on is a switch of voice, not a stop: Kestrel's own voice ends what it speaks, so that only
    // one voice speaks, and the typed conversation's words that wait go to the voice session.
    @Test
    fun turningKestrelOnEndsTheOwnVoiceAndTheWaitingWordsGoToTheSession() = runTest {
        val channel = channel()
        val held = CompletableDeferred<Unit>()
        offHeld = held
        val shown = emitted(channel, ChannelOutput.Said("One.", typedCopy = true), ChannelOutput.Said("Two.", typedCopy = true))
        runCurrent()
        assertEquals(listOf("One."), offSpoken)

        voice.turnOn()
        runCurrent()

        assertTrue(shown.isCompleted)
        assertEquals(1, offEnds)
        assertEquals(0, offStops)
        assertEquals(listOf("One."), offSpoken)
        assertEquals(listOf("Two."), voice.said)
    }

    // Plan 7F: Kestrel's own voice counts every stop of Kestrel's speech, as the voice session does: also the
    // Orchestrator's own, as the wake word's.
    @Test
    fun kestrelsOwnVoiceCountsEveryStopOfKestrelsSpeech() = runTest {
        val channel = channel()
        val held = CompletableDeferred<Unit>()
        offHeld = held
        emitted(channel, ChannelOutput.Said("One.", typedCopy = true), ChannelOutput.Said("Two.", typedCopy = true))
        runCurrent()

        voice.stop()
        held.complete(Unit)
        runCurrent()

        assertEquals(listOf("One."), offSpoken)
        assertEquals(1, offStops)
    }

    // Plan 7F: the count of the owner's Stops for Kestrel's own voice is that voice's own; the channel hands it the count
    // that held when the words came, so that a Stop after the channel's check still keeps them unspoken.
    @Test
    fun kestrelsOwnVoiceGetsTheStopCountThatHeldWhenTheWordsCame() = runTest {
        val channel = channel()
        channel.show(ChannelOutput.Said("One.", typedCopy = true))
        channel.stopSpeech()
        channel.show(ChannelOutput.Said("Two.", typedCopy = true))

        assertEquals(listOf("One.", "Two."), offSpoken)
        assertEquals(listOf(0L, 1L), offAsked)
    }

    // Plan 7F: the same rule for the voice session: the words take their arrival when the engine emits them, before they
    // wait for their turn, so that the Orchestrator learns of them before a stop that comes while they wait.
    @Test
    fun theVoiceSessionsWordsTakeTheirArrivalWhenTheyCome() = runTest {
        val channel = channel()
        voice.holds = true
        val waiting = emitted(channel, ChannelOutput.Said("One."), ChannelOutput.Report(3, "Two."))
        runCurrent()

        channel.stopSpeech()
        runCurrent()
        voice.holds = false
        emitted(channel, ChannelOutput.Said("Three."))
        runCurrent()

        assertTrue(waiting.isCompleted)
        assertEquals(listOf("came 1", "came 2", "says 1", "stop", "says 2", "came 3", "says 3"), voice.order)
        assertEquals(listOf("One.", "Three."), voice.said)
    }

    // Plan 7F: the owner's typed answer, with Kestrel on, cancels the typed question's spoken copy, and the channel
    // withdraws that question, which stops its speech; the words after it, and words that ended by themselves, withdraw
    // nothing.
    @Test
    fun aCancelledQuestionsCopyWithdrawsItsQuestionAlone() = runTest {
        val channel = channel()
        voice.holds = true
        val copy = launch { channel.show(ChannelOutput.Said("Which one?", question = 5)) }
        runCurrent()
        assertEquals(listOf<Int?>(5), voice.questions)

        copy.cancel()
        runCurrent()
        assertEquals(listOf(5), voice.withdrawn)

        voice.holds = false
        channel.show(ChannelOutput.Said("Done."))
        channel.show(ChannelOutput.Said("Which one?", question = 6))
        assertEquals(listOf<Int?>(5, null, 6), voice.questions)
        assertEquals(listOf(5), voice.withdrawn)
    }

    // Without a card, as without a screen session, the voice still answers (plan 7F): the question stays spoken, also
    // when a voice session is ready again, and the spoken answer, which withdraws the question, ends it.
    @Test
    fun aCardThatGivesNoAnswerLeavesTheQuestionToTheVoice() = runTest {
        val channel = channel()
        val confirmation = sending()
        val asking = async { channel.ask(ChannelQuestion(5, confirmation.question, QuestionKind.CONFIRM, confirmation.spoken, confirmation = confirmation)) }
        runCurrent()
        support.noAnswer()
        runCurrent()
        assertEquals(1, support.cards.size)
        assertFalse(asking.isCompleted)

        voice.phase.value = SessionPhase.CLOSED
        runCurrent()
        voice.phase.value = SessionPhase.READY
        runCurrent()
        val spoken = Asked(5, "Send it to Mila? Say confirm or cancel.", QuestionKind.CONFIRM, voice = true)
        assertEquals(listOf(spoken, spoken), voice.asked)
        assertFalse(asking.isCompleted)
        assertEquals(0, support.releases)
        assertEquals(emptyList<Int>(), voice.withdrawn)

        asking.cancel()
        runCurrent()
        assertEquals(listOf(5), voice.withdrawn)
        assertEquals(1, support.releases)
    }

    // The desk shows its card from the test's background scope, which advanceUntilIdle leaves alone; so the test lets the
    // audio's settling delay pass and then runs everything that is due, the desk's card too.
    private fun TestScope.afterTheAudioSettled() {
        advanceTimeBy(AUDIO_SETTLE_MILLIS)
        runCurrent()
    }

    private fun sending() = Confirmation("Send it to Mila?", "Send it to Mila?", Category.SENDING, listOf("Mila"), "Viber", null, null, null)

    private data class Asked(val number: Int, val text: String, val kind: QuestionKind, val voice: Boolean)

    private class FakeVoice : VoicePath {
        override val phase = MutableStateFlow(SessionPhase.READY)
        val said = mutableListOf<String>()
        val finals = mutableListOf<Boolean>()
        val shown = mutableListOf<String>()
        val asked = mutableListOf<Asked>()
        val handOvers = mutableListOf<String>()
        val withdrawn = mutableListOf<Int>()

        // While [holds], each speech lasts until the test ends it, through [ends] in order.
        var holds = false
        val ends = ArrayDeque<CompletableDeferred<Unit>>()

        // What reaches the Orchestrator, in its order: the words' arrivals, the stops and the says. As in the Rules, a stop
        // keeps the words that arrived before it unspoken, whenever they are said.
        val order = mutableListOf<String>()
        private var arrived = 0L
        private var stoppedThrough = 0L

        override fun came(): Long = (++arrived).also { order += "came $it" }

        // As the Orchestrator's own stop of Kestrel's speech, as the wake word's: the words that came before it are not
        // spoken, the speech that plays ends, and Kestrel's own voice stops too (onSpeechStopped).
        fun stop() {
            stopsArrivals()
            sayingStopped()
        }

        private fun stopsArrivals() {
            order += "stop"
            stoppedThrough = arrived
        }

        private var speechStopped: () -> Unit = {}

        override fun onSpeechStopped(action: () -> Unit) {
            speechStopped = action
        }

        private var on = false

        // Runs right after each read of [kestrelOn], as a switch of voice that comes just then.
        var afterRead: () -> Unit = {}

        override val kestrelOn: Boolean
            get() = on.also { afterRead() }

        private var turnedOn: () -> Unit = {}

        override fun onKestrelOn(action: () -> Unit) {
            turnedOn = action
        }

        // As the Orchestrator when Kestrel turns on: Effect.EndOwnVoice, a switch of voice, not a stop.
        fun turnOn() {
            on = true
            turnedOn()
        }

        private fun sayingStopped() {
            ends.removeFirstOrNull()?.complete(Unit)
            speechStopped()
        }

        val questions = mutableListOf<Int?>()
        val doneReports = mutableListOf<String>()

        /** The questions whose guard passed. */
        val cleared = mutableListOf<Int>()
        var narrationsCut = 0

        /** The texts of which the voice leaves a part out. */
        val leavesOut = mutableSetOf<String>()

        /** The sound's rule that goes with each speech to the player. */
        val rules = mutableListOf<() -> Boolean>()

        override suspend fun narrate(text: String, arrival: Long, may: () -> Boolean) = try {
            say(text, arrival, may = may)
            Unit
        } catch (e: CancellationException) {
            narrationsCut++
            throw e
        }

        override suspend fun say(text: String, arrival: Long, final: Boolean, question: Int?, done: Boolean, may: () -> Boolean): Boolean {
            rules += may
            if (done) doneReports += text
            order += "says $arrival"
            if (arrival <= stoppedThrough) return false
            said += text
            finals += final
            questions += question
            if (holds) CompletableDeferred<Unit>().also(ends::addLast).await()
            return text in leavesOut
        }

        override fun show(text: String) {
            shown += text
        }

        override fun ask(question: Int, text: String, kind: QuestionKind) {
            asked += Asked(question, text, kind, voice = !AnswerGate.guarded(kind) || cleared.lastOrNull() == question)
            cleared.clear()
        }

        override fun cleared(question: Int) {
            cleared += question
        }

        override fun handOver(text: String) {
            handOvers += text
        }

        override fun withdraw(question: Int) {
            withdrawn += question
        }

        // As Listening with the Rules: the owner's Stop keeps the words that came before it unspoken also while Kestrel
        // does not speak, and the Orchestrator stops Kestrel's speech only while it speaks.
        override fun stopSpeaking() {
            stopsArrivals()
            if (ends.isNotEmpty()) sayingStopped()
        }
    }

    private class FakeSupport : OwnerScreen, OtherAudio, HandOverSignals, PermissionDialog {
        private var answer = CompletableDeferred<CardChoice?>()
        val cards = mutableListOf<OwnerCard>()
        override val connections = MutableStateFlow(1)
        var releases = 0
        var playing = false
        var pauseStops = true
        var kestrelPolls = 0
        val opened = mutableListOf<HandOverKind>()
        val endedByItself = CompletableDeferred<Unit>()
        var android = PermissionEnd.GRANTED
        val asked = mutableListOf<List<String>>()

        fun tap(choice: CardChoice) {
            answer.complete(choice)
        }

        // The card's screen session went before an answer: the card gives none.
        fun noAnswer() {
            answer.complete(null)
        }

        override suspend fun card(card: OwnerCard): ScreenTap? {
            cards += card
            answer = CompletableDeferred()
            return answer.await()?.let { ScreenTap(it, screens.value) }
        }

        override val screens = MutableStateFlow(ScreenStatus(ScreenReading.UNLOCKED, offs = 0, seq = 0))

        override fun screenStatus(): ScreenStatus = screens.value

        override suspend fun releaseBar() {
            releases++
        }

        override suspend fun kestrelInFront(): Boolean = (kestrelPolls > 0).also { if (it) kestrelPolls-- }

        override fun playing(): Boolean = playing

        override suspend fun pause() {
            if (pauseStops) playing = false
        }

        override suspend fun opened(kind: HandOverKind) {
            opened += kind
        }

        override suspend fun endedByItself(kind: HandOverKind) {
            if (kind == HandOverKind.ACCESS) endedByItself.await() else awaitCancellation()
        }

        override suspend fun ask(permissions: List<String>): PermissionEnd {
            asked += permissions
            return android
        }
    }

    private companion object {
        const val AUDIO_SETTLE_MILLIS = 500L

        // A question whose Markdown reading would drop the link's target, the marks and the escapes.
        const val MEMORY_QUESTION = "Remember this: 'homepage = [work](https://other.example/) **bold** `code` \\_x\\_'?"
    }
}
