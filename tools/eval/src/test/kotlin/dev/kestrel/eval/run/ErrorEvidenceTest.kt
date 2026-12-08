package dev.kestrel.eval.run

import dev.kestrel.eval.task.FakeRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** The evidence of a run that ended KESTREL_ERROR: Kestrel's own error lines, without any other text (gate 8H). */
class ErrorEvidenceTest {
    private val run = FakeRun()
    private val folder = Files.createTempDirectory("evidence")

    // The lines of logcat's main and crash buffers in `-v epoch`, as the device's filter gives them, with the texts that the
    // file must never hold: a message after a class, a thread's name, free text in Kestrel's tag and a line of another app.
    private val logcat = listOf(
        "--------- beginning of main",
        "         1796716390.101  1696  1720 W Kestrel : A goal's round failed: java.lang.IllegalStateException",
        "         1796716390.101  1696  1720 W Kestrel :     at dev.kestrel.conversation.goal.GoalRunner\$round\$2.invokeSuspend(GoalRunner.kt:192)",
        "         1796716390.101  1696  1720 W Kestrel :     at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)",
        "         1796716390.102  1696  1720 W Kestrel : Caused by: java.io.IOException: secret words of the screen",
        "         1796716390.102  1696  1720 W Kestrel :     at java.lang.reflect.Method.invoke(Native Method)",
        "         1796716390.102  1696  1720 W Kestrel :     ... 12 more",
        "         1796716390.103  1696  1720 I Kestrel : the owner said secret words",
        "         1796716390.104  1696  1720 W Kestrel : free text with secret words",
        "         1796716390.105  4242  4242 E Gmail   : java.lang.RuntimeException: secret mail",
        "--------- beginning of crash",
        "         1796716391.200  1696  1731 E AndroidRuntime: FATAL EXCEPTION: secret thread name",
        "         1796716391.200  1696  1731 E AndroidRuntime: Process: dev.kestrel, PID: 1696",
        "         1796716391.200  1696  1731 E AndroidRuntime: java.lang.RuntimeException: secret message",
        "         1796716391.200  1696  1731 E AndroidRuntime: \tat dev.kestrel.app.agent.AgentService.onCreate(AgentService.kt:41)",
        "         1796716391.200  1696  1731 E AndroidRuntime: \tSuppressed: kotlinx.coroutines.internal.DiagnosticCoroutineContextException: [secret]",
    )

    @Test
    fun onlyKestrelsErrorClassesAndStackFramesAreKeptAndEveryOtherTextIsLeftOut() {
        val kept = ErrorLines.keep(logcat)

        assertEquals(
            listOf(
                "1796716390.101 1696 1720 W Kestrel: failed: java.lang.IllegalStateException",
                "1796716390.101 1696 1720 W Kestrel:     at dev.kestrel.conversation.goal.GoalRunner\$round\$2.invokeSuspend(GoalRunner.kt:192)",
                "1796716390.101 1696 1720 W Kestrel:     at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)",
                "1796716390.102 1696 1720 W Kestrel: Caused by: java.io.IOException",
                "1796716390.102 1696 1720 W Kestrel:     at java.lang.reflect.Method.invoke(Native Method)",
                "1796716390.102 1696 1720 W Kestrel:     ... 12 more",
                "1796716390.104 1696 1720 W Kestrel: [left out]",
                "1796716391.200 1696 1731 E AndroidRuntime: FATAL EXCEPTION",
                "1796716391.200 1696 1731 E AndroidRuntime: Process: dev.kestrel",
                "1796716391.200 1696 1731 E AndroidRuntime: java.lang.RuntimeException",
                "1796716391.200 1696 1731 E AndroidRuntime:     at dev.kestrel.app.agent.AgentService.onCreate(AgentService.kt:41)",
                "1796716391.200 1696 1731 E AndroidRuntime: Suppressed: kotlinx.coroutines.internal.DiagnosticCoroutineContextException",
            ),
            kept,
        )
        assertTrue(kept.toString(), kept.none { "secret" in it })
    }

    @Test
    fun aSaveReadsKestrelsUidAndTagsSinceTheRunsStartAndWritesTheKeptLinesToAFileOfTheResultsFolder() {
        run.adb.on("^date \\+%s$") { "1796716383" }
        run.adb.on("^dumpsys package dev\\.kestrel$") { "  Package [dev.kestrel] (1a2b):\n    appId=10353" }
        run.adb.on("^logcat ") { logcat.joinToString("\n") }
        val evidence = ErrorEvidence(run.device, folder, run.clock)

        val since = evidence.mark()
        val file = evidence.save("email-self", 3, since)

        assertEquals(
            "logcat -d -v epoch -b main,crash -t 1796716383.000 --uid=10353 Kestrel:W AndroidRuntime:E libc:F '*:S'",
            run.adb.commands.single { it.startsWith("logcat") },
        )
        assertEquals(folder, file.parent)
        assertTrue(file.fileName.toString(), file.fileName.toString().startsWith("kestrel-error-email-self-run3-"))
        val text = Files.readAllLines(file)
        assertTrue(text.toString(), text.contains("1796716390.101 1696 1720 W Kestrel: failed: java.lang.IllegalStateException"))
        assertTrue(text.toString(), text.contains("# since: 1796716383 (the device's clock at the run's start)"))
        assertTrue(text.toString(), text.none { "secret" in it })
    }

    @Test
    fun aRunWhoseStartCouldNotBeReadSavesTheWholeBuffersAndSaysSo() {
        run.adb.on("^dumpsys package dev\\.kestrel$") { "    appId=10353" }
        val evidence = ErrorEvidence(run.device, folder, run.clock)

        val since = evidence.mark()
        val file = evidence.save("email-self", 1, since)

        assertNull(since)
        assertEquals("logcat -d -v epoch -b main,crash --uid=10353 Kestrel:W AndroidRuntime:E libc:F '*:S'", run.adb.commands.single { it.startsWith("logcat") })
        val text = Files.readAllLines(file)
        assertTrue(text.toString(), text.contains("# since: the buffers' start (the run's start could not be read)"))
        assertTrue(text.toString(), text.contains("# no error line of Kestrel's was found"))
    }
}
