package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Refusal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

/** Plan 9B's fast loop: what `androidworld replay` sends again and how it reports the samples. */
class BenchmarkReplayTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun trial() = folder.root.toPath().also { trial ->
        Files.writeString(
            trial.resolve("tasks.jsonl"),
            """
            {"task": "TasksDueNextWeek", "attempt": "a1"}
            {"task": "ContactsAddContact", "attempt": "b1"}
            {"task": "TasksDueNextWeek", "attempt": "a2"}
            {"task": "TasksDueNextWeek", "attempt": "a3"}
            """.trimIndent() + "\n",
        )
        val requests = Files.createDirectories(trial.resolve("requests"))
        Files.writeString(requests.resolve("a1.jsonl"), "{}\n")
        Files.writeString(
            requests.resolve("a2.jsonl"),
            """
            {"kind": "step", "step": 1, "n": 1}
            {"kind": "step", "step": 9, "n": 2}
            {"kind": "audit", "step": 9, "n": 3}
            {"kind": "step", "step": 9, "n": 4}
            """.trimIndent() + "\n",
        )
    }

    @Test
    fun theTasksNewestAttemptThatRecordedItsRequestsIsReplayed() {
        val trial = trial()

        assertEquals("a2", BenchmarkReplay.attemptOf(trial, "TasksDueNextWeek"))
        assertThrows(Refusal::class.java) { BenchmarkReplay.attemptOf(trial, "ContactsAddContact") }
        assertThrows(Refusal::class.java) { BenchmarkReplay.attemptOf(trial, "Missing") }
    }

    @Test
    fun theRequestOfTheKindAtTheStepIsItsLastRecordAndAMissingOneNamesWhatIsRecorded() {
        val file = trial().resolve("requests").resolve("a2.jsonl")

        assertEquals("""{"kind": "step", "step": 9, "n": 4}""", BenchmarkReplay.recordOf(file, BenchmarkReplay.STEP, 9))
        assertEquals("""{"kind": "audit", "step": 9, "n": 3}""", BenchmarkReplay.recordOf(file, BenchmarkReplay.AUDIT, 9))
        val missing = assertThrows(Refusal::class.java) { BenchmarkReplay.recordOf(file, BenchmarkReplay.AUDIT, 1) }
        assertTrue(missing.message!!.contains("step@1, step@9, audit@9, step@9"))
    }

    @Test
    fun theReportCountsTheSamplesWhoseChoiceDiffersFromTheRunsAndLeavesFailedSamplesOut() {
        val result = Json.parseToJsonElement(
            """
            {"kind": "audit", "step": 9, "role": "lightweight", "model": "gpt-6-luna", "millis": 12345,
             "rebuilt": {"maxOutputTokens": 4096, "recordedMaxOutputTokens": 1024, "reasoning": null, "recordedReasoning": null,
                         "systemChanged": false, "toolsChanged": true, "imagesLeftOut": 0},
             "recorded": {"choice": "unavailable", "judgement": null, "stop": "MAX_TOKENS", "outputTokens": 1024, "reasoningTokens": 1024, "call": null},
             "samples": [
               {"sample": 1, "millis": 9000, "choice": "accepted", "stop": "TOOL_CALL", "outputTokens": 1500, "reasoningTokens": 1400, "call": null},
               {"sample": 2, "millis": 9100, "choice": "unavailable", "stop": "MAX_TOKENS", "outputTokens": 4096, "reasoningTokens": 4096, "call": null},
               {"sample": 3, "millis": 300, "error": "timeout"}
             ]}
            """.trimIndent(),
        ).jsonObject

        val lines = BenchmarkReplay.report("TasksDueNextWeek", "a2", result)

        assertEquals("choice changed in 1 of 3 samples", lines.last())
        assertTrue(lines[1], lines[1].startsWith("rebuilt: maxOutputTokens 4096 (recorded 1024)"))
        assertTrue(lines[1], lines[1].contains("tools changed yes"))
        assertTrue(lines[2], lines[2].startsWith("recorded: unavailable; stop MAX_TOKENS, output 1024 tokens"))
        assertTrue(lines[5], lines[5].endsWith("error timeout"))
    }
}
