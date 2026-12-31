package dev.kestrel.conversation.machine

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Interruption
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.goal.OpenWait
import dev.kestrel.agent.port.WaitEnd
import dev.kestrel.agent.port.WaitFor
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.DialogueEvent
import dev.kestrel.conversation.model.ConversationSnapshot
import dev.kestrel.conversation.model.GoalHold
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.GoalWait
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.PhoneSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A goal that waits for a time that the owner named or for a notification (main spec 11.7): he has his phone, and a lock or a call only delays it. */
class WaitRulesTest : MachineTesting() {
    private val words = "Waiting until 14:33"

    private fun waiting(from: ConversationState = acting(), millis: Long = FIVE_MINUTES): MachineStep =
        step(from, ConversationEvent.Dialogue(DialogueEvent.Waits(7, words, millis)))

    private fun signal(state: ConversationState, signal: PhoneSignal): MachineStep = step(state, ConversationEvent.Signal(signal))

    private fun timeUp(state: ConversationState): MachineStep = step(state, ConversationEvent.TimerEnded(Timer.WAIT, state.timers.wait))

    private fun watching(state: ConversationState = acting()): MachineStep =
        step(state, ConversationEvent.Dialogue(DialogueEvent.Waits(7, words, FIVE_MINUTES, WaitFor.SCREEN)))

    @Test
    fun onlyAScreenWaitIsInterruptedByATouchLockOrCallEvenAsItRegisters() {
        val watch = watching().state
        assertEquals(Interruption.TOUCH, step(watch, ConversationEvent.Touched).effect<ConversationEffect.InterruptGoal>().cause)
        for (away in listOf(PhoneSignal.LOCKED, PhoneSignal.RINGING, PhoneSignal.CALL_ACTIVE)) {
            for (interrupted in listOf(signal(watch, away), watching(signal(acting(), away).state))) {
                assertTrue(interrupted.has<ConversationEffect.InterruptGoal>())
                assertFalse(timeUp(interrupted.state).has<ConversationEffect.EndWait>())
                assertTrue(step(interrupted.state, spoken(InputIntent.Stop)).has<ConversationEffect.CancelGoal>())
            }
        }
    }

    @Test
    fun theOwnerUsesHisPhoneWhileTheGoalWaitsAndItGoesOnAtItsTime() {
        val began = waiting()
        assertEquals(GoalWait(words, now + FIVE_MINUTES, 7), began.state.goal!!.wait)
        assertEquals(ConversationEffect.StartTimer(Timer.WAIT, 1, FIVE_MINUTES), began.effect<ConversationEffect.StartTimer>())
        assertTrue("its end survives the process", began.has<ConversationEffect.Persist>())

        assertTrue("a touch interrupts nothing", step(began.state, ConversationEvent.Touched).effects.isEmpty())

        val up = timeUp(began.state)
        assertEquals(ConversationEffect.EndWait(7, WaitEnd.TIME), up.effect<ConversationEffect.EndWait>())
        assertEquals("while Kestrel says that it goes on, his touches still interrupt nothing", GoalPhase.WAITING, up.state.goal!!.phase)
        val done = step(up.state, ConversationEvent.Dialogue(DialogueEvent.WaitDone(7, WaitEnd.TIME))).state.goal!!
        assertEquals(GoalPhase.ACTING to null, done.phase to done.wait)
    }

    // The time comes while the phone is locked: the lock screen says that the task waits, and the unlock itself goes on.
    @Test
    fun aWaitThatComesDueOnALockedPhoneGoesOnAfterTheUnlockWithoutAQuestion() {
        val locked = signal(waiting().state, PhoneSignal.LOCKED)
        assertEquals("the lock pauses nothing", GoalPhase.WAITING, locked.state.goal!!.phase)
        assertTrue(locked.outputs().isEmpty())

        val due = timeUp(locked.state)
        assertFalse(due.has<ConversationEffect.EndWait>())
        assertEquals(listOf(ChannelOutput.WhileLocked(outcome = null)), due.outputs())
        assertEquals(ConversationEffect.StartTimer(Timer.HOLD, due.state.timers.hold, GoalRules.HOLD_MILLIS), due.effect<ConversationEffect.StartTimer>())

        val back = signal(due.state, PhoneSignal.UNLOCKED)
        assertEquals(ConversationEffect.EndWait(7, WaitEnd.TIME), back.effect<ConversationEffect.EndWait>())
        assertFalse(back.has<ConversationEffect.AskContinueGoal>())
        assertTrue("the hold is over", step(back.state, ConversationEvent.TimerEnded(Timer.HOLD, due.state.timers.hold)).effects.isEmpty())

        val unlockedBefore = signal(locked.state, PhoneSignal.UNLOCKED)
        assertTrue("an unlock before the time changes nothing", unlockedBefore.effects.isEmpty())
    }

    @Test
    fun aWaitThatComesDueDuringACallGoesOnAfterItWithoutAWordMeanwhile() {
        val calling = signal(signal(waiting().state, PhoneSignal.RINGING).state, PhoneSignal.CALL_ACTIVE).state
        val due = timeUp(calling)
        assertTrue(due.outputs().isEmpty())
        assertFalse(due.has<ConversationEffect.EndWait>())
        assertTrue(signal(due.state, PhoneSignal.CALL_IDLE).has<ConversationEffect.EndWait>())
    }

    @Test
    fun aDueWaitWhoseOwnerStaysAwayEndsAfterThirtyMinutes() {
        val due = timeUp(signal(waiting().state, PhoneSignal.LOCKED).state)
        val expired = step(due.state, ConversationEvent.TimerEnded(Timer.HOLD, due.state.timers.hold))
        assertEquals(ConversationEffect.CancelGoal(EndReason.PAUSED_TOO_LONG), expired.effect<ConversationEffect.CancelGoal>())
    }

    @Test
    fun continueACommandAndStopEndTheWait() {
        val state = waiting().state
        val go = spoken(InputIntent.Continue)
        assertEquals(ConversationEffect.EndWait(7, WaitEnd.GO_ON, OwnerAct(go.input)), step(state, go).effect<ConversationEffect.EndWait>())

        val words = spoken("Make it ten minutes")
        val spoke = step(state, words)
        assertEquals(listOf(ConversationEffect.SteerGoal("Make it ten minutes", words.input.channel), ConversationEffect.EndWait(7, WaitEnd.SPOKE, OwnerAct(words.input))), spoke.effects.filterNot { it == ConversationEffect.Persist })

        assertEquals(ConversationEffect.CancelGoal(EndReason.CANCELLED), step(state, spoken(InputIntent.Stop)).effect<ConversationEffect.CancelGoal>())
    }

    // The notification's button may reach Kestrel just before the unlock that Android asked for.
    @Test
    fun goOnNowOnALockedPhoneWaitsForTheUnlock() {
        val locked = signal(waiting().state, PhoneSignal.LOCKED).state
        val asked = step(locked, spoken(InputIntent.Continue))
        assertFalse(asked.has<ConversationEffect.EndWait>())
        assertEquals(WaitEnd.GO_ON, signal(asked.state, PhoneSignal.UNLOCKED).effect<ConversationEffect.EndWait>().end)
        assertTrue("the time that comes meanwhile changes nothing", timeUp(asked.state).effects.isEmpty())
    }

    @Test
    fun aLockWhileKestrelSaysThatItGoesOnPausesTheGoal() {
        val locked = signal(timeUp(waiting().state).state, PhoneSignal.LOCKED).state
        val done = step(locked, ConversationEvent.Dialogue(DialogueEvent.WaitDone(7, WaitEnd.TIME)))
        assertEquals(GoalHold.LOCK, done.state.goal!!.hold)
        assertTrue(done.has<ConversationEffect.PauseGoal>())
        assertTrue(signal(done.state, PhoneSignal.UNLOCKED).has<ConversationEffect.AskContinueGoal>())
    }

    @Test
    fun aChangeOfThePhonesClockSetsTheTimerAnew() {
        val state = waiting().state
        val changed = signal(state, PhoneSignal.CLOCK_CHANGED)
        assertEquals(ConversationEffect.RetimeWait(7), changed.effect<ConversationEffect.RetimeWait>())
        val retimed = waiting(changed.state, millis = 1_000)
        assertEquals(ConversationEffect.StartTimer(Timer.WAIT, 2, 1_000), retimed.effect<ConversationEffect.StartTimer>())
        assertTrue("the older timer changes nothing", step(retimed.state, ConversationEvent.TimerEnded(Timer.WAIT, 1)).effects.isEmpty())
        assertTrue(timeUp(retimed.state).has<ConversationEffect.EndWait>())
        assertFalse("no wait, nothing to set", signal(acting(), PhoneSignal.CLOCK_CHANGED).has<ConversationEffect.RetimeWait>())
    }

    // The process ended during the wait: the goal is held as every goal is, its 30 minutes count from the wait's end, and the
    // round that goes on knows when that is.
    @Test
    fun aRestartKeepsTheWaitsEndForTheRoundThatGoesOn() {
        val goal = waiting(millis = 2_400_000).state.goal!!
        val stored = ConversationSnapshot(id, now, now, open = true, testMode = false, goal = goal, records = listOf(record()))
        val restored = step(idle, ConversationEvent.Restored(stored))
        assertEquals(GoalHold.RESTART, restored.state.goal!!.hold)
        assertEquals(GoalRules.HOLD_MILLIS + 2_400_000, restored.effects.filterIsInstance<ConversationEffect.StartTimer>().single { it.timer == Timer.HOLD }.millis)

        val resumed = step(restored.state, spoken(InputIntent.Continue))
        assertEquals(OpenWait(now + 2_400_000), resumed.effect<ConversationEffect.ResumeGoal>().wait)
        assertNull(resumed.state.goal!!.wait)

        now += 2_400_000 + GoalRules.HOLD_MILLIS
        assertEquals(EndReason.PAUSED_TOO_LONG, step(idle, ConversationEvent.Restored(stored)).effect<ConversationEffect.EndHeldGoal>().reason)
    }

    @Test
    fun aRefusalOfTheGoalServiceDuringTheWaitKeepsItsEndToo() {
        val refused = step(waiting().state, ConversationEvent.BackgroundRefused(1)).state
        val closed = step(refused, ConversationEvent.Dialogue(DialogueEvent.WaitDone(7, null))).state
        val held = ended(closed, TaskReport(EndReason.INTERRUPTED, interruption = Interruption.BACKGROUND_REFUSED), null).state
        assertEquals(OpenWait(now + FIVE_MINUTES), step(held, spoken(InputIntent.Continue)).effect<ConversationEffect.ResumeGoal>().wait)
    }

    private fun forNotification(): ConversationState =
        step(acting(), ConversationEvent.Dialogue(DialogueEvent.Waits(7, "Waiting for a message from Ana, until 14:33 at most", FIVE_MINUTES, WaitFor.NOTIFICATION))).state

    private fun came(state: ConversationState): MachineStep = step(state, ConversationEvent.Dialogue(DialogueEvent.WaitCame(7)))

    @Test
    fun whatCameEndsTheWaitBeforeItsTimeAndHisTouchesInterruptNothingUntilTheTaskTakesHisPhone() {
        val up = came(forNotification())
        assertEquals(ConversationEffect.EndWait(7, WaitEnd.CAME), up.effect<ConversationEffect.EndWait>())

        val told = step(up.state, ConversationEvent.Dialogue(DialogueEvent.WaitDone(7, WaitEnd.CAME))).state
        assertEquals(GoalPhase.ACTING, told.goal!!.phase)
        assertTrue(step(told, ConversationEvent.Touched).effects.isEmpty())
        assertTrue("a lock pauses it as ever", signal(told, PhoneSignal.LOCKED).has<ConversationEffect.PauseGoal>())

        val taken = step(told, ConversationEvent.Dialogue(DialogueEvent.PhoneTaken)).state
        assertTrue(step(taken, ConversationEvent.Touched).has<ConversationEffect.InterruptGoal>())
    }

    // The message comes while the phone is locked: the task can't go on, so it waits for the unlock and then goes on by itself.
    @Test
    fun whatComesOnALockedPhoneOrDuringACallWaitsForTheOwner() {
        val locked = came(signal(forNotification(), PhoneSignal.LOCKED).state)
        assertFalse(locked.has<ConversationEffect.EndWait>())
        assertEquals("the lock screen says no name", listOf(ChannelOutput.WhileLocked(outcome = null)), locked.outputs())
        assertTrue("the time that comes meanwhile changes nothing", timeUp(locked.state).effects.isEmpty())
        val back = signal(locked.state, PhoneSignal.UNLOCKED)
        assertEquals(ConversationEffect.EndWait(7, WaitEnd.CAME), back.effect<ConversationEffect.EndWait>())
        assertFalse(back.has<ConversationEffect.AskContinueGoal>())

        val calling = came(signal(signal(forNotification(), PhoneSignal.RINGING).state, PhoneSignal.CALL_ACTIVE).state)
        assertTrue(calling.outputs().isEmpty() && !calling.has<ConversationEffect.EndWait>())
        assertTrue(signal(calling.state, PhoneSignal.CALL_IDLE).has<ConversationEffect.EndWait>())
    }

    @Test
    fun whatAnOlderWaitWaitedForChangesNothing() {
        assertTrue(step(waiting().state, ConversationEvent.Dialogue(DialogueEvent.WaitCame(6))).effects.isEmpty())
        assertTrue(came(acting()).effects.isEmpty())
    }

    @Test
    fun aRestartKeepsWhatTheGoalWaitedFor() {
        val stored = ConversationSnapshot(id, now, now, open = true, testMode = false, goal = forNotification().goal, records = listOf(record()))
        val restored = step(idle, ConversationEvent.Restored(stored)).state
        assertEquals(OpenWait(now + FIVE_MINUTES, WaitFor.NOTIFICATION), step(restored, spoken(InputIntent.Continue)).effect<ConversationEffect.ResumeGoal>().wait)
    }

    private fun record() = dev.kestrel.conversation.context.RecordBuilder.started(1, now, dev.kestrel.conversation.model.InputChannel.TEXT, "Wait")

    private companion object {
        const val FIVE_MINUTES = 300_000L
    }
}
