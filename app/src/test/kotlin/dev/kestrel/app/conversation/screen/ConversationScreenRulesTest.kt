package dev.kestrel.app.conversation.screen

import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.conversation.SentInput
import dev.kestrel.app.goal.ForegroundState
import dev.kestrel.app.goal.GoalTexts
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.machine.HoldReason
import dev.kestrel.conversation.machine.QuietClock
import dev.kestrel.conversation.model.AppUse
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.GoalEnding
import dev.kestrel.conversation.model.GoalHold
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the conversation screen shows and does (design 10.1 and 10.2 of sub-project 7; plan 7F). */
class ConversationScreenRulesTest {
    private val id = ConversationId("0".repeat(32))
    private val other = ConversationId("1".repeat(32))
    private val none = ForegroundState()
    private val inForeground = ForegroundState(GoalPhase.ACTING, running = true, settled = true)

    @Test
    fun aTypedCommandLeavesTheScreenOnlyOnceAndroidAnsweredTheServicesStart() {
        val idle = ConversationView(id = id, command = 1, quiet = QuietClock.Running(1, 0))
        val armed = ConversationScreenRules.sent(ScreenState(), SentInput(InputIntent.Command("Open Viber"), idle))
        val acting = idle.copy(command = 2, goal = GoalPhase.ACTING, quiet = QuietClock.Held(HoldReason.GOAL))

        // The coordinator has not seen the goal yet, or Android has not answered its start: the screen stays in front.
        assertEquals(emptyList<ScreenEffect>(), ConversationScreenRules.viewed(armed, acting, none, nowWall = 0).effects)
        val starting = ForegroundState(GoalPhase.ACTING, running = false, settled = false)
        assertEquals(emptyList<ScreenEffect>(), ConversationScreenRules.viewed(armed, acting, starting, nowWall = 0).effects)

        val started = ConversationScreenRules.viewed(armed, acting, inForeground, nowWall = 0)
        assertEquals(listOf(ScreenEffect.Leave), started.effects)
        // Once only: the goal's next view moves nothing.
        assertEquals(emptyList<ScreenEffect>(), ConversationScreenRules.viewed(started.state, acting.copy(step = 2), inForeground, nowWall = 0).effects)
    }

    @Test
    fun aRequestWithoutAGoalKeepsTheScreenAndTheOwnersActionEndsWithItsReply() {
        val idle = ConversationView(id = id, command = 1, quiet = QuietClock.Running(1, 0))
        // "Remember that …" is Kestrel's own request: the screen stays and shows its reply.
        assertEquals(ScreenState(), ConversationScreenRules.sent(ScreenState(), SentInput(InputIntent.Remember("door code", "4521"), idle)))

        // A command that starts no goal, as without a provider profile: its reply ends the wait for work.
        val armed = ConversationScreenRules.sent(ScreenState(), SentInput(InputIntent.Command("Open Viber"), idle))
        val replied = ConversationScreenRules.viewed(armed, idle.copy(command = 2, quiet = QuietClock.Running(2, 0)), none, nowWall = 0).state
        assertNull(replied.armed)
        // A later goal that a spoken command started while the screen is in front moves nothing.
        val later = ConversationScreenRules.viewed(replied, idle.copy(command = 3, goal = GoalPhase.ACTING), inForeground, nowWall = 0)
        assertEquals(emptyList<ScreenEffect>(), later.effects)
        // The microphone waits for the spoken command's goal as a typed command does.
        val listening = ConversationScreenRules.listened(replied, idle.copy(command = 3), tap = 1)
        assertEquals(listOf(ScreenEffect.Leave), ConversationScreenRules.viewed(listening, idle.copy(command = 4, goal = GoalPhase.ACTING), inForeground, nowWall = 0).effects)
        assertNull(ConversationScreenRules.left(listening).armed)
    }

    // Review M1: the owner's act on the screen ends with it, so that a goal that he then starts by voice moves nothing.
    @Test
    fun anAnswerArmsOnlyForItsOwnGoalAndEndsWhenThatGoalEnds() {
        val asking = ConversationView(id = id, command = 1, goal = GoalPhase.ASKING, asking = QuestionKind.FREE, goalRecord = 1)
        val answered = ConversationScreenRules.sent(ScreenState(), SentInput(InputIntent.Answer(ChannelAnswer.Text("Mila")), asking))
        val voiceGoal = ConversationView(id = id, command = 2, goal = GoalPhase.ACTING, goalRecord = 2)

        // The answered goal ends before a view of it acting meets a settled service: the answer's act is over.
        val ended = ConversationScreenRules.viewed(answered, ConversationView(id = id, command = 1, quiet = QuietClock.Running(1, 0)), none, nowWall = 0).state
        assertNull(ended.armed)
        assertEquals(emptyList<ScreenEffect>(), ConversationScreenRules.viewed(ended, voiceGoal, inForeground, nowWall = 0).effects)
        // The same when the views between them were conflated: another goal acting is not the answer's work.
        assertEquals(emptyList<ScreenEffect>(), ConversationScreenRules.viewed(answered, voiceGoal, inForeground, nowWall = 0).effects)
        // The answered goal going on moves the screen.
        assertEquals(listOf(ScreenEffect.Leave), ConversationScreenRules.viewed(answered, asking.copy(goal = GoalPhase.ACTING), inForeground, nowWall = 0).effects)
    }

    @Test
    fun aTapOnTheMicrophoneThatHearsNoCommandEndsTheTapsAct() {
        val idle = ConversationView(id = id, command = 1, quiet = QuietClock.Running(1, 0))
        val voiceGoal = idle.copy(command = 2, goal = GoalPhase.ACTING, goalRecord = 2)

        val listening = ConversationScreenRules.listened(ScreenState(), idle, tap = 2)
        val unheard = ConversationScreenRules.heardNoCommand(listening, listOf(2))
        assertNull(unheard.armed)
        assertEquals(emptyList<ScreenEffect>(), ConversationScreenRules.viewed(unheard, voiceGoal, inForeground, nowWall = 0).effects)
        // Review M1 of Task 8: the end of another tap's listening ends nothing.
        assertEquals(listening, ConversationScreenRules.heardNoCommand(listening, listOf(1)))
        // A listening without a command ends no typed command's wait.
        val typed = ConversationScreenRules.sent(ScreenState(), SentInput(InputIntent.Command("Open Viber"), idle))
        assertEquals(typed, ConversationScreenRules.heardNoCommand(typed, listOf(2)))
    }

    @Test
    fun theTasksBarSaysWhatItDoesOrWaitsForAndWhyItIsPaused() {
        fun goal(view: ConversationView) = ConversationScreenRules.ui(ScreenState(), view, null).goal

        assertEquals(GoalControls.None, goal(ConversationView(id = id)))
        assertEquals(GoalControls.Working("Now: Opening Viber"), goal(ConversationView(id = id, goal = GoalPhase.ACTING, doing = "Opening Viber")))
        assertEquals(GoalControls.Working("Now: ${TaskWords.NEXT_STEP}"), goal(ConversationView(id = id, goal = GoalPhase.ACTING)))
        assertEquals(GoalControls.Working(TaskWords.GOES_ON_AFTER_ANSWER), goal(ConversationView(id = id, goal = GoalPhase.ASKING)))
        assertEquals(GoalControls.Working(TaskWords.GOES_ON_AFTER_CONFIRM), goal(ConversationView(id = id, goal = GoalPhase.ASKING, asking = QuestionKind.CONFIRM)))
        assertEquals(GoalControls.Working(TaskWords.GOES_ON_AFTER_STEP), goal(ConversationView(id = id, goal = GoalPhase.HANDED_OVER)))
        // A wait for a time has Stop and Continue, which goes on now, and takes his additions (main spec 11.7).
        val waits = ConversationView(id = id, goal = GoalPhase.WAITING, waiting = "Waiting until 14:33")
        assertEquals(GoalControls.Held("Waiting until 14:33. Continue goes on now."), goal(waits))
        assertEquals(SendMeaning.ADDS, SendMeaning.of(waits, ended = false))
        // Plan 7E: while the round waits behind the owner's instant command, the screen says so where the goal shows.
        assertEquals(GoalControls.Working(GoalTexts.BEHIND_COMMAND), goal(ConversationView(id = id, goal = GoalPhase.ACTING, waitsBehindCommand = true)))
        // Each cause of a pause says its own why; the two kinds of call are one to the owner.
        val reasons = GoalHold.entries.associateWith { hold -> (goal(ConversationView(id = id, goal = hold.phase, hold = hold)) as GoalControls.Held).why }
        assertTrue("$reasons", reasons.values.all { it.startsWith("Paused because") })
        assertEquals(GoalHold.entries.size - 1, reasons.values.toSet().size)
        assertFalse(ConversationScreenRules.ui(ScreenState(), ConversationView(id = id), null).stopAndNew)
        assertTrue(ConversationScreenRules.ui(ScreenState(), ConversationView(id = id, goal = GoalPhase.ACTING), null).stopAndNew)
    }

    // Review I1 of Task 7: the open continue or limit card carries the goal's buttons, so the goal row shows none of its own.
    @Test
    fun aContinueOrLimitCardReplacesTheGoalsButtons() {
        val going = ConversationView(id = id, goal = GoalPhase.ACTING, asking = QuestionKind.CONTINUE_GOAL)
        val goOn = OwnerCard(5, "Continue the task?", listOf(CardChoice.Stop, CardChoice.Continue), question = 5, kind = QuestionKind.CONTINUE_GOAL)
        assertEquals(GoalControls.None, ConversationScreenRules.ui(ScreenState(), going, goOn).goal)
        // The card then says why the task was paused, which the bar would have said.
        val locked = going.copy(goal = GoalPhase.PAUSED, hold = GoalHold.LOCK)
        assertEquals(TaskWords.paused(GoalHold.LOCK), ConversationScreenRules.ui(ScreenState(), locked, goOn).cardNote.why)
        val atLimit = ConversationView(id = id, goal = GoalPhase.PAUSED_AT_LIMIT, hold = GoalHold.LIMIT, asking = QuestionKind.LIMIT)
        val limit = goOn.copy(key = 6, question = 6, kind = QuestionKind.LIMIT)
        assertEquals(GoalControls.None, ConversationScreenRules.ui(ScreenState(), atLimit, limit).goal)

        // Another question's card leaves the goal's buttons where they are.
        val free = OwnerCard(7, "Which Mila?", listOf(CardChoice.Reply), question = 7, kind = QuestionKind.FREE)
        val asking = ConversationScreenRules.ui(ScreenState(), going.copy(goal = GoalPhase.ASKING, asking = QuestionKind.FREE), free)
        assertEquals(GoalControls.Working(TaskWords.GOES_ON_AFTER_ANSWER) to null, asking.goal to asking.cardNote.why)
    }

    // A confirmation is answered over the app in which the task acted last, so the screen names that app.
    @Test
    fun theCardsNoteNamesTheAppInWhichTheTaskActedLast() {
        val record = CommandRecord(2, 0, InputChannel.TEXT, "Write to Mila", apps = listOf(AppUse("Chrome", "a"), AppUse("Viber", "b")))
        val view = ConversationView(id = id, goal = GoalPhase.ASKING, asking = QuestionKind.CONFIRM, goalRecord = 2, records = listOf(record.copy(number = 1, apps = listOf(AppUse("Clock", "c"))), record))

        assertEquals("Viber", ConversationScreenRules.ui(ScreenState(), view, null).cardNote.app)
        assertNull(ConversationScreenRules.ui(ScreenState(), view.copy(records = emptyList()), null).cardNote.app)
    }

    // Design 6.4: the screen says before the owner sends a message what it does, by the conversation's own rules.
    @Test
    fun theScreenSaysWhatTheNextMessageDoesInEverySituation() {
        fun sends(view: ConversationView, ended: Long? = null) = ConversationScreenRules.ui(ScreenState(endedAtWall = ended), view, null).sends
        val asking = ConversationView(id = id, goal = GoalPhase.ASKING)

        assertEquals(SendMeaning.NEW_TASK, sends(ConversationView()))
        assertEquals(SendMeaning.NEW_TASK, sends(ConversationView(id = id)))
        assertEquals(SendMeaning.NEW_CONVERSATION, sends(ConversationView(), ended = 1_000))
        assertEquals(SendMeaning.ADDS, sends(ConversationView(id = id, goal = GoalPhase.ACTING)))
        assertEquals(SendMeaning.ANSWERS, sends(asking.copy(asking = QuestionKind.FREE)))
        assertEquals(SendMeaning.ANSWERS, sends(ConversationView(id = id, asking = QuestionKind.SWITCH)))
        assertEquals(SendMeaning.DECLINES, sends(asking.copy(asking = QuestionKind.CONFIRM)))
        assertEquals(SendMeaning.STEP_FIRST, sends(ConversationView(id = id, goal = GoalPhase.HANDED_OVER)))
        assertEquals(SendMeaning.GOES_ON_FIRST, sends(ConversationView(id = id, goal = GoalPhase.PAUSED, hold = GoalHold.LOCK, asking = QuestionKind.CONTINUE_GOAL)))
        assertEquals(SendMeaning.CONTINUES, sends(ConversationView(id = id, goal = GoalPhase.INTERRUPTED, hold = GoalHold.TOUCH)))
        // While "stop" ends the task, a message waits for its end and then starts its own.
        assertEquals(SendMeaning.NEW_TASK, sends(ConversationView(id = id, goal = GoalPhase.ACTING, goalEnding = GoalEnding.STOPPING)))
    }

    @Test
    fun aClosedConversationKeepsItsTranscriptWithItsEndUntilANewOneOpens() {
        val record = CommandRecord(1, 1_000, InputChannel.TEXT, "Open Viber", answer = "Done.")
        var state = ConversationScreenRules.viewed(ScreenState(), ConversationView(id = id, command = 1, records = listOf(record)), none, nowWall = 1_000).state
        state = ConversationScreenRules.viewed(state, ConversationView(command = 1), none, nowWall = 61_000).state

        // Plan 8B: the screen still shows the closed conversation's transcript, by its id, with its records and its end.
        val closed = ConversationScreenRules.ui(state, ConversationView(command = 1), null)
        assertEquals(Triple(id, listOf(record), 61_000L), Triple(closed.shown, closed.records, closed.endedAtWall))

        val next = CommandRecord(1, 70_000, InputChannel.VOICE, "Call Ana")
        state = ConversationScreenRules.viewed(state, ConversationView(id = other, command = 2, records = listOf(next)), none, nowWall = 70_000).state
        val opened = ConversationScreenRules.ui(state, ConversationView(), null)
        assertEquals(Triple(other, listOf(next), null), Triple(opened.shown, opened.records, opened.endedAtWall))
    }

    @Test
    fun newConversationStopsAGoalFirstAndThenStartsAfreshOnAClearScreen() {
        val record = CommandRecord(1, 1_000, InputChannel.TEXT, "Open Viber")
        val working = ConversationView(id = id, command = 1, goal = GoalPhase.ACTING, records = listOf(record))
        val shown = ConversationScreenRules.viewed(ScreenState(), working, inForeground, nowWall = 0).state

        val stop = ConversationScreenRules.newConversation(shown, working)
        assertEquals(listOf(ScreenEffect.Submit(InputIntent.Stop)), stop.effects)
        val ended = ConversationScreenRules.viewed(stop.state, working.copy(goal = null), none, nowWall = 0)
        assertEquals(listOf(ScreenEffect.Submit(InputIntent.NewConversation)), ended.effects)
        val closed = ConversationScreenRules.viewed(ended.state, ConversationView(command = 1), none, nowWall = 5_000)
        assertNull(ConversationScreenRules.ui(closed.state, ConversationView(), null).shown)

        // Without a goal it closes the open conversation at once; with none open the screen only starts afresh.
        val asked = ConversationScreenRules.newConversation(shown, working.copy(goal = null))
        assertEquals(listOf(ScreenEffect.Submit(InputIntent.NewConversation)), asked.effects)
        val stillOpen = ConversationScreenRules.viewed(asked.state, working.copy(goal = null), none, nowWall = 0).state
        assertEquals(ScreenState(), ConversationScreenRules.viewed(stillOpen, ConversationView(command = 1), none, nowWall = 1).state)
        assertEquals(ScreenStep(ScreenState()), ConversationScreenRules.newConversation(closed.state, ConversationView()))
    }

    @Test
    fun anAnswerLeavesOnlyWhenTheGoalGoesOn() {
        val asking = ConversationView(id = id, command = 1, goal = GoalPhase.ASKING, asking = QuestionKind.FREE)
        val limit = asking.copy(asking = QuestionKind.LIMIT)

        assertTrue(ConversationScreenRules.leaves(InputIntent.Answer(ChannelAnswer.Text("Mila")), asking))
        assertTrue(ConversationScreenRules.leaves(InputIntent.Answer(ChannelAnswer.Yes), limit))
        assertFalse(ConversationScreenRules.leaves(InputIntent.Answer(ChannelAnswer.No), limit))
        assertFalse(ConversationScreenRules.leaves(InputIntent.Answer(ChannelAnswer.Yes), ConversationView(id = id, asking = QuestionKind.SWITCH)))
        assertTrue(ConversationScreenRules.leaves(InputIntent.Continue, ConversationView(id = id, goal = GoalPhase.INTERRUPTED, hold = GoalHold.TOUCH)))
        assertFalse(ConversationScreenRules.leaves(InputIntent.Continue, ConversationView(id = id)))
        assertFalse(ConversationScreenRules.leaves(InputIntent.Stop, asking))
        assertFalse(ConversationScreenRules.leaves(InputIntent.NewConversation, ConversationView()))
    }
}
