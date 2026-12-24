package dev.kestrel.eval.task

import dev.kestrel.eval.config.LocalConfig
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.run.ConversationGuard
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.ErrorEvidence
import dev.kestrel.eval.run.FakeAgentSettings
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.Markers
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.Runner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * A scripted device for the tests of whole tasks (design D4 of sub-project 6): Kestrel's hooks answer as a run that
 * passes, and a test changes one answer to make it fail. [memory] holds the test aliases' keys, so that a test sees that
 * the alias left Kestrel's memory again.
 */
class TaskBench(kind: DeviceKind = DeviceKind.EMULATOR, config: LocalConfig = LocalConfig.EMPTY, private val live: Boolean = false) {
    val run = FakeRun(kind, config = config)
    val adb get() = run.adb
    var end = "state=done end=FINISHED steps=3 workMs=9000 credits=0.00 confirmed=0 unconfirmed=0 shareItems=0 beforeTestMode=0 model=scripted"
    var replyMarker = "1"
    var recipient = "match"
    var selfChat = "yes"
    val memory = mutableSetOf<String>()
    val agentSettings = FakeAgentSettings(adb)

    init {
        adb.hook("AGENT_SCRIPT") { extras ->
            if (extras["clear"] == "true") {
                "script=none"
            } else if (extras["check"] == "true") {
                "script=valid replies=3"
            } else {
                "script=installed replies=3"
            }
        }
        adb.hook("VOICE") { "sent" }
        adb.hook("AGENT_STATE") { "phase=running asking=none work=running-task handOver=none confirming=none" }
        adb.hook("AGENT_TASK") { extras ->
            when {
                extras["marker"] != null -> "state=done marker=$replyMarker"
                extras["recipient"] != null -> "state=done recipient=$recipient"
                else -> end
            }
        }
        adb.hook("AGENT_MEMORY") { extras ->
            val key = extras.getValue("key")
            when {
                extras["has"] == "true" -> if (key in memory) "has=yes" else "has=no"
                extras["add"] == "true" -> { memory.add(key); "keys=${memory.size} added=$key" }
                else -> { memory.remove(key); "keys=${memory.size}" }
            }
        }
        adb.hook("SELFCHAT_CHECK") { "selfchat=$selfChat signs=telegram-title" }
    }

    /** Whether the last [run] reached rounds that sent a request ([Runner.reachedRounds]). */
    var reachedRounds = false
        private set

    /** One run of [task] with the scripted model of its dry run for [fixture]'s customizations, or live, with its checks for [fixture]. */
    fun run(task: Task, fixture: String = "none"): RunLine {
        val hooks = if (run.device.kind == DeviceKind.A71) run.hooks.inSession("s1") else run.hooks
        val runner = Runner(
            run.device, hooks, run.restores, run.clock, run.console, run.scope.config, run.scope.work, LineWriter(run.console, null),
            RunOptions(live), {}, ConversationGuard(hooks, run.clock), {}, run.accessibility, ErrorEvidence(run.device, run.scope.work, run.clock), Markers(),
            fixture = fixture,
        )
        return runner.run(task, if (live) null else DryScripts.of(task.dryRun!!.scriptsFor(fixture)), 1, "maple heron").also { reachedRounds = runner.reachedRounds }
    }

    /** Every restore ran, and no test alias is left. */
    fun assertPutBack() {
        assertEquals(0, run.restores.size)
        assertTrue(memory.isEmpty())
    }
}
