package dev.kestrel.app.agent

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Interruption
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.providers.http.ProviderError
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentTextsTest {
    @Test
    fun aFinishedTaskSaysItsSendsAndThenTheSummary() {
        val report = TaskReport(EndReason.FINISHED, summary = "The message is in My Notes.", sends = listOf("Sent to My Notes on Viber."))

        assertEquals("Sent to My Notes on Viber. The message is in My Notes.", AgentTexts.sentence(report, "Copilot"))
        assertEquals("Done.", AgentTexts.sentence(TaskReport(EndReason.FINISHED), "Copilot"))
    }

    // The model leaves a confirmed send out of its summary because Kestrel names it, also when it could not check the result.
    @Test
    fun anUnverifiedTaskSaysItsSendsToo() {
        val report = TaskReport(EndReason.UNVERIFIED, summary = "The photo went with it.", sends = listOf("Sent to Ana on Viber."))

        assertEquals("Sent to Ana on Viber. I think it's done, but I couldn't check it: The photo went with it.", AgentTexts.sentence(report, "Copilot"))
        assertEquals(
            "Sent to Ana on Viber. I think it's done, but I couldn't check it.",
            AgentTexts.sentence(report.copy(summary = null), "Copilot"),
        )
    }

    @Test
    fun aSpecificVerificationFailureReplacesTheOptimisticSummary() {
        val warning = "I couldn't check that the new timer is running. Please check the clock."
        val report = TaskReport(EndReason.UNVERIFIED, detail = warning, summary = "Your timer is running.", sends = listOf("Sent to My Notes."))

        assertEquals("Sent to My Notes. $warning", AgentTexts.sentence(report, "Copilot"))
    }

    @Test
    fun anyOtherEndSaysItsReasonAndWhatTheTaskDid() {
        val stopped = TaskReport(EndReason.DECLINED, ledger = listOf("opened Viber", "typed the message", "scrolled down"))
        val failed = TaskReport(EndReason.PROVIDER, error = ProviderError.Timeout)

        assertEquals("I stopped because you said no. I opened Viber, typed the message and scrolled down.", AgentTexts.sentence(stopped, "Copilot"))
        assertEquals("Copilot did not answer in time. I didn't change anything.", AgentTexts.sentence(failed, "Copilot"))
        assertEquals(
            "Bank Intesa is on your list of agent-free apps, so I won't act in it. I didn't change anything.",
            AgentTexts.sentence(TaskReport(EndReason.AGENT_FREE, detail = "Bank Intesa"), "Copilot"),
        )
    }

    // Spec 10.6: the sentence on a model that is gone stands only for that error.
    @Test
    fun aTaskWhoseModelIsGoneSaysWhatToUseInstead() {
        val gone = "Copilot doesn't offer GPT-Old any more."

        assertEquals("$gone I didn't change anything.", AgentTexts.sentence(TaskReport(EndReason.PROVIDER, error = ProviderError.ModelUnavailable), "Copilot", gone))
        assertEquals(
            "Copilot did not answer in time. I didn't change anything.",
            AgentTexts.sentence(TaskReport(EndReason.PROVIDER, error = ProviderError.Timeout), "Copilot", gone),
        )
    }

    // A tap to a screen without a title has no words in the ledger, and it may still have changed something.
    @Test
    fun aTaskThatActedNeverSaysThatItChangedNothing() {
        val stopped = TaskReport(EndReason.CANCELLED, acted = true)

        assertEquals("Cancelled. I did something that I can't name, so please check the app.", AgentTexts.sentence(stopped, "Copilot"))
        assertEquals("Cancelled. I didn't change anything.", AgentTexts.sentence(stopped.copy(acted = false), "Copilot"))
    }

    @Test
    fun aRoundThatCannotStartSaysWhy() {
        assertEquals("I couldn't start the task: ${AgentTexts.NO_PROFILE}", AgentTexts.couldNotStart(AgentTexts.NO_PROFILE))
    }

    // Plan 7A: a round's limit says what is done and left from the checklist, and what the task did without one.
    @Test
    fun aLimitsEndSaysWhatIsDoneAndLeftFromTheChecklist() {
        val checklist = Checklist(listOf(ChecklistItem("c1", "Open Viber", ItemState.DONE, step = 2), ChecklistItem("c2", "Reply to Mila", ItemState.TODO)))

        assertEquals(
            "I stopped at the limit, as you said. Done: 1 of 2 steps. Left: Reply to Mila.",
            AgentTexts.sentence(TaskReport(EndReason.STOPPED_AT_LIMIT, ledger = listOf("opened Viber"), checklist = checklist), "Copilot"),
        )
        assertEquals(
            "I stopped at the limit because you didn't answer. I opened Viber.",
            AgentTexts.sentence(TaskReport(EndReason.PAUSED_AT_LIMIT, ledger = listOf("opened Viber")), "Copilot"),
        )
    }

    // Plan 7A: an interruption says that Kestrel stopped, and why when Kestrel's own screen stayed in front; plan 7E: an
    // interruption by Android's refusal of the goal service says that, and the conversation adds how to go on.
    @Test
    fun anInterruptionSaysThatKestrelStoppedAndWhy() {
        assertEquals(
            "I stopped because Kestrel's own screen stayed in front. I opened Viber.",
            AgentTexts.sentence(TaskReport(EndReason.INTERRUPTED, interruption = Interruption.KESTREL_SCREEN, ledger = listOf("opened Viber")), "Copilot"),
        )
        assertEquals(
            "I stopped. I didn't change anything.",
            AgentTexts.sentence(TaskReport(EndReason.INTERRUPTED, interruption = Interruption.TOUCH), "Copilot"),
        )
        assertEquals(
            "Android didn't let me start working in the background. I opened Viber.",
            AgentTexts.sentence(TaskReport(EndReason.INTERRUPTED, interruption = Interruption.BACKGROUND_REFUSED, ledger = listOf("opened Viber")), "Copilot"),
        )
    }
}
