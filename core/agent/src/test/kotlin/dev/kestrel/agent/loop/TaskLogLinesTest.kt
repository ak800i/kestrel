package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.safety.HandOverKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskLogLinesTest {
    // The stored form: entries of the last 7 days and the owner's exported files have it (spec 13.5).
    @Test
    fun theEntriesKeepTheirStoredForm() {
        assertEquals("request: call Ana", TaskLogLines.request("call Ana"))
        assertEquals("routine tap: Result (step 2): went back (12 ms)", TaskLogLines.step("tap", "Result (step 2): went back", 12, routine = true))
        assertEquals("question: Send it? answer: YES", TaskLogLines.question("Send it?", ConfirmEnd.YES))
        assertEquals(
            "tap: category=payments sources=[LABEL_WORDS] beforeTestMode=HandOver(PAYMENT) decision=HandOver(PAYMENT)",
            TaskLogLines.decision("tap", "payments", listOf("LABEL_WORDS"), TaskLogLines.handOver(HandOverKind.PAYMENT), TaskLogLines.handOver(HandOverKind.PAYMENT)),
        )
        assertEquals("provider: Timeout", TaskLogLines.providerFailed(ProviderError.Timeout))
        assertEquals(
            "end=FINISHED steps=3 workMs=7000 credits=0.0 in=0 out=0 cacheRead=0 cacheWrite=0 summary: Done. ledger: opened Viber; went back",
            TaskLogLines.end(TaskReport(EndReason.FINISHED, summary = "Done.", steps = 3, workMillis = 7_000, ledger = listOf("opened Viber", "went back"))) { it },
        )
    }

    @Test
    fun anEntryReadsBackAsWhatWasWritten() {
        assertEquals("find the answer: now", (TaskLogLines.note(TaskLogLines.request("find the answer: now")) as TaskLogLine.Request).text)

        val step = TaskLogLines.action(TaskLogLines.step("tap", "Result (step 4): tapped \"Pay (2 ms)\" (Button) → refused: it is protected.\nmore", 31)) as TaskLogLine.Step
        assertEquals("tap" to "Result (step 4): tapped \"Pay (2 ms)\" (Button) → refused: it is protected.\nmore", step.tool to step.line)

        val question = TaskLogLines.safety(TaskLogLines.question("Send “my answer: YES”\nto Ana?", ConfirmEnd.TIMEOUT)) as TaskLogLine.Question
        assertEquals("Send “my answer: YES”\nto Ana?" to ConfirmEnd.TIMEOUT, question.question to question.answer)

        val end = TaskLogLines.note(TaskLogLines.end(TaskReport(EndReason.DECLINED, steps = 5, workMillis = 900)) { it }) as TaskLogLine.End
        assertEquals(listOf(EndReason.DECLINED, 5, 900L, null), listOf(end.end, end.steps, end.workMillis, end.summary))
        val said = TaskLogLines.note(TaskLogLines.end(TaskReport(EndReason.FINISHED, summary = "One.\nTwo.")) { it }) as TaskLogLine.End
        assertEquals("One.\nTwo.", said.summary)
    }

    @Test
    fun onlyAHandOverAndTestModesOwnBlockSayMoreThanTheStepAfterThem() {
        fun read(before: String, decision: String) = TaskLogLines.safety(TaskLogLines.decision("tap", "sending", listOf("DECLARED", "COMPOSE"), before, decision))

        for (kind in HandOverKind.entries) assertEquals(TaskLogLine.HandedOver(kind), read(TaskLogLines.handOver(kind), TaskLogLines.handOver(kind)))
        assertEquals(TaskLogLine.StoppedByTestMode, read("Confirm", "Block"))
        assertEquals(TaskLogLine.Other, read("Block", "Block"))
        assertEquals(TaskLogLine.Other, read("Run", "Run"))
    }

    @Test
    fun everyErrorOfAProviderIsReadBack() {
        val errors = listOf(
            ProviderError.Unauthorized, ProviderError.SignInExpired("copilot"), ProviderError.SignInSwitchedOff("copilot"), ProviderError.CredentialUnavailable,
            ProviderError.ModelUnavailable, ProviderError.RateLimited(null, "slow"), ProviderError.ServerError(503), ProviderError.Timeout, ProviderError.Unreachable,
            ProviderError.NotAllowed, ProviderError.LocalNetworkNotAllowed, ProviderError.QuotaOrPolicy(429, "used_up"), ProviderError.BadRequest(400, null),
            ProviderError.BadCredential, ProviderError.Malformed,
        )

        assertEquals(errors, errors.map { (TaskLogLines.error(TaskLogLines.providerFailed(it)) as TaskLogLine.ProviderFailed).error })
        assertEquals(TaskLogLine.ProviderFailed(null), TaskLogLines.error("provider: SomethingNew(status=1)"))
        assertEquals(TaskLogLine.Other, TaskLogLines.error("memory: java.io.IOException"))
    }

    @Test
    fun anEntryOfNoKnownFormIsLeftToItsOwnText() {
        assertEquals(TaskLogLine.Other, TaskLogLines.note("end=SOMETHING_NEW steps=1 workMs=2 credits=0 summary:  ledger: "))
        assertEquals(TaskLogLine.Other, TaskLogLines.action("tap: opened Cc and Bcc before the question (done)"))
        assertEquals(TaskLogLine.Other, TaskLogLines.safety("a sentence"))
    }

    @Test
    fun theReasonForGivingUpComesFromTheModelsCall() {
        assertEquals("It's \"locked\"; sorry.", TaskLogLines.failReason("reasoning; fail {\"reason\":\"It's \\\"locked\\\"; sorry.\"}; in=1 out=2 credits=0.3"))
        assertNull(TaskLogLines.failReason("tap {\"reason\":\"no\"}; in=1"))
        assertNull(TaskLogLines.failReason("fail {\"reason\":; in=1"))
    }
}
