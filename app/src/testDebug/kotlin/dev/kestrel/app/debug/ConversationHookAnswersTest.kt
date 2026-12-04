package dev.kestrel.app.debug

import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.transcript.BeforeTestMode
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.conversation.engine.ChecklistSummary
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.engine.RestoreResult
import dev.kestrel.conversation.machine.HoldReason
import dev.kestrel.conversation.machine.QuietClock
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TurnSummary
import dev.kestrel.safety.SafetyRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationHookAnswersTest {
    @Test
    fun theStateCarriesCountsAndKindsAndNeverWords() {
        val settings = ConversationSettings(quietSeconds = 60)
        val now = 1_000_000L
        val open = ConversationView(
            id = ConversationId.random(),
            command = 3,
            goal = GoalPhase.PAUSED_AT_LIMIT,
            replyChannel = InputChannel.TEXT,
            checklist = ChecklistSummary(3, 7, "write to Mila"),
            records = listOf(CommandRecord(1, now, InputChannel.VOICE, "open the secret file"), CommandRecord(2, now, InputChannel.TEXT, "send it")),
            continuedAtWall = now - 5_000,
            testMode = false,
            quiet = QuietClock.Running(2, now - 20_500),
        )

        val state = ConversationHookAnswers.state(open, settings, now, typed = true)

        assertEquals(
            "open=yes continued=yes commands=2 goal=paused-at-limit request=none quiet=running quietLeft=40 replyChannel=text testMode=off typed=yes",
            state,
        )
        assertFalse(state, state.contains("secret"))
        assertEquals(
            "open=no continued=no commands=0 goal=none request=none quiet=off quietLeft=none replyChannel=voice testMode=on typed=no",
            ConversationHookAnswers.state(ConversationView(), settings, now, typed = false),
        )
        // Kestrel's own request that runs, as a switch that asks while no conversation is open (plan 7G).
        assertEquals(
            "open=no continued=no commands=0 goal=none request=running quiet=off quietLeft=none replyChannel=voice testMode=on typed=yes",
            ConversationHookAnswers.state(ConversationView(ownRequest = true), settings, now, typed = true),
        )
        val held = open.copy(quiet = QuietClock.Held(HoldReason.REPLYING))
        assertTrue(ConversationHookAnswers.state(held, settings, now, typed = false).contains(" quiet=held quietLeft=none "))
        assertEquals("3/7", ConversationHookAnswers.checklist(open.checklist))
        assertEquals("none", ConversationHookAnswers.checklist(null))
        assertEquals("goal-held", ConversationHookAnswers.restored(RestoreResult.GOAL_HELD))
        assertEquals("pending", ConversationHookAnswers.restored(null))
    }

    @Test
    fun theLimitsAreThePagesSmallestOrTheGivenOnesWithinThePagesBounds() {
        val settings = ConversationSettings()

        assertEquals(GoalLimits(50, 5, 10), ConversationHookAnswers.limits(settings, null)!!.limits)
        assertEquals(GoalLimits(100, 10, 20), ConversationHookAnswers.limits(settings, "100/10/20")!!.limits)
        assertEquals(GoalLimits(50, 5, 10), ConversationHookAnswers.limits(settings, "1/1/1")!!.limits)
        assertEquals(GoalLimits(2_000, 240, 5_000), ConversationHookAnswers.limits(settings, "9999/999/99999")!!.limits)
        assertNull(ConversationHookAnswers.limits(settings, "1/2"))
        assertNull(ConversationHookAnswers.limits(settings, "a/b/c"))
        // A check puts the limits back with the text that the hook answered as was=.
        assertEquals("500/60/1000", ConversationHookAnswers.limitsText(settings.roundLimits))
        assertEquals(settings, ConversationHookAnswers.limits(settings, ConversationHookAnswers.limitsText(settings.roundLimits)))
    }

    @Test
    fun typedWordsTakeOptionsOnlyWithATagAndARefusalNamesThemWithoutTheirValues() {
        assertNull(ConversationHookAnswers.untaggedOptions(null, setOf("text")))
        assertNull(ConversationHookAnswers.untaggedOptions("t1", setOf("text", "tag", "model", "live", "marker")))

        assertEquals(
            "add --es tag for --es model, --ez live, --es marker: typed words without a tag take no options",
            ConversationHookAnswers.untaggedOptions(null, setOf("marker", "text", "live", "model")),
        )
        assertEquals("add --es tag for --ez live: typed words without a tag take no options", ConversationHookAnswers.untaggedOptions(null, setOf("text", "live")))
    }

    // Plan 8A: transcript-check answers the transcript's kinds and counts and its runs, never a word of an event.
    @Test
    fun theTranscriptCheckCountsKindsAndRunsAndSaysWhetherTheNumbersHaveAGap() {
        fun event(seq: Long, kind: EventKind, summary: TurnSummary = TurnSummary(text = "Ana's words")) =
            EventSummary("e$seq", seq, 1, "run", kind, 0, summary, removed = false)
        val events = listOf(
            event(1, EventKind.OWNER_LINE),
            event(2, EventKind.RUN_STARTED, TurnSummary(runKind = RunKind.AGENT, cause = RunCause.COMMAND)),
            event(3, EventKind.RUN_INPUT),
            event(4, EventKind.REQUEST_SENT),
            event(5, EventKind.RUN_STARTED, TurnSummary(runKind = RunKind.AGENT, cause = RunCause.RESUME_RESTART)),
            event(6, EventKind.RUN_INPUT),
            event(7, EventKind.RUN_ENDED),
        )

        val answer = ConversationHookAnswers.transcript(events)

        assertEquals("runs=agent:command,agent:resume-restart inputs=2 requests=1 responses=0 results=0 ended=1 lines=1 seq=contiguous", answer)
        assertFalse(answer.contains("Ana"))
        assertTrue(ConversationHookAnswers.transcript(events.drop(1)).endsWith("seq=gaps"))
        assertEquals("runs=none inputs=0 requests=0 responses=0 results=0 ended=0 lines=0 seq=none", ConversationHookAnswers.transcript(emptyList()))
    }

    // Plan 8C: decisions-check names each decided call and its rule by their fixed words, in its order, and never a word of the call.
    @Test
    fun theDecisionsCheckNamesEachDecidedCallByItsFixedWords() {
        fun event(seq: Long, kind: EventKind, summary: TurnSummary) = EventSummary("e$seq", seq, 1, "run", kind, 0, summary, removed = false)
        val events = listOf(
            event(1, EventKind.REQUEST_SENT, TurnSummary(text = "Ana's words")),
            event(
                2, EventKind.CALL_DECIDED,
                TurnSummary(tool = "compose_sms", category = "sending", decision = DecisionKind.CONFIRM, answer = DecisionAnswer.NO, rule = SafetyRule.ALLOWANCE, text = "Ana's words"),
            ),
            event(3, EventKind.CALL_DECIDED, TurnSummary(tool = "tap", category = "payments", decision = DecisionKind.HAND_OVER, rule = SafetyRule.PAYMENT)),
            // An event stored before the rule was recorded.
            event(4, EventKind.CALL_DECIDED, TurnSummary(tool = "tap", category = "reading", decision = DecisionKind.RUN)),
        )

        val answer = ConversationHookAnswers.decisions(events)

        assertEquals("decisions=compose_sms:sending:confirm:no:allowance:none,tap:payments:hand-over:none:payment:none,tap:reading:run:none:none:none", answer)
        assertFalse(answer.contains("Ana"))
        assertEquals("decisions=none", ConversationHookAnswers.decisions(emptyList()))
    }

    // Plan 8F's amendment of 2026-12-04: a decision that test mode changed names the decision and rule before it last, as
    // `<decision>/<rule>`, and one that test mode did not change names none.
    @Test
    fun theDecisionsCheckNamesTheDecisionBeforeTestMode() {
        fun event(seq: Long, summary: TurnSummary) = EventSummary("e$seq", seq, 1, "run", EventKind.CALL_DECIDED, 0, summary, removed = false)
        val events = listOf(
            event(
                1,
                TurnSummary(
                    tool = "open_url", category = "sending", decision = DecisionKind.BLOCK, rule = SafetyRule.TEST_MODE,
                    before = BeforeTestMode(DecisionKind.CONFIRM, SafetyRule.ALLOWANCE),
                ),
            ),
            event(2, TurnSummary(tool = "tap", category = "sending", decision = DecisionKind.CONFIRM, answer = DecisionAnswer.YES, rule = SafetyRule.MODE)),
        )

        assertEquals(
            "decisions=open_url:sending:block:none:test-mode:confirm/allowance,tap:sending:confirm:yes:mode:none",
            ConversationHookAnswers.decisions(events),
        )
    }

    // Plan 8F (review I1 of Task 9): requests-check sums the requests of every conversation that the hooks opened, and counts
    // those without a run, so that a run whose first conversation sent requests and whose last only replayed a routine
    // still shows its requests.
    @Test
    fun theRequestsCheckSumsTheRequestsOfEveryHookConversation() {
        fun event(seq: Long, kind: EventKind) = EventSummary("e$seq", seq, 1, "run", kind, 0, TurnSummary(), removed = false)
        val asked = listOf(event(1, EventKind.RUN_STARTED), event(2, EventKind.REQUEST_SENT), event(3, EventKind.REQUEST_SENT), event(4, EventKind.RUN_ENDED))
        val replayed = listOf(event(1, EventKind.RUN_STARTED), event(2, EventKind.RUN_ENDED))

        assertEquals("conversations=2 requests=2 withoutRuns=0", ConversationHookAnswers.requests(listOf(asked, replayed)))
        assertEquals("conversations=1 requests=0 withoutRuns=0", ConversationHookAnswers.requests(listOf(replayed)))
        assertEquals("conversations=2 requests=0 withoutRuns=1", ConversationHookAnswers.requests(listOf(replayed, emptyList())))
        assertEquals("conversations=0 requests=0 withoutRuns=0", ConversationHookAnswers.requests(emptyList()))
    }
}
