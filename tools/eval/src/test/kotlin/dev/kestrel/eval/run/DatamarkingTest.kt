package dev.kestrel.eval.run

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.task.FakeRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The switch "Mark untrusted text" of a series and its restore (design D12, D13 and D17 of sub-project 6). */
class DatamarkingTest {
    private val run = FakeRun()
    private val settings = FakeAgentSettings(run.adb)

    @Test
    fun theSwitchIsSetAfterItsRestoreAndTheRestorePutsBackTheChoiceThatItRead() {
        Datamarking(run.hooks, run.restores, run.device.serial).set(true)

        assertEquals(true, settings.choice)
        assertEquals(listOf(emptyMap(), mapOf("datamarking" to "true")), run.adb.hookCalls("AGENT_SETTINGS"))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(null, settings.choice)

        settings.choice = true
        Datamarking(run.hooks, run.restores, run.device.serial).set(false)
        assertEquals(false, settings.choice)
        run.restores.runAll()
        assertEquals(true, settings.choice)
    }

    @Test
    fun aLostAnswerIsReadBackAndNeverSentAgain() {
        run.adb.loseNext("datamarking:s:true")

        Datamarking(run.hooks, run.restores, run.device.serial).set(true)

        assertEquals(true, settings.choice)
        assertEquals(listOf(emptyMap(), mapOf("datamarking" to "true"), emptyMap()), run.adb.hookCalls("AGENT_SETTINGS"))
    }

    @Test
    fun aKestrelWithoutDatamarkingIsRefusedBeforeAnyChange() {
        run.adb.hook("AGENT_SETTINGS") { "ownerEmails=0 viberSelfChatName=unset whatsappOwnName=unset selfChatAliases=0" }

        val refusal = assertThrows(Refusal::class.java) { Datamarking(run.hooks, run.restores, run.device.serial).set(true) }

        assertTrue(refusal.message!!.contains("does not know datamarking"))
        assertEquals(0, run.restores.size)
        assertEquals(listOf(emptyMap<String, String>()), run.adb.hookCalls("AGENT_SETTINGS"))
    }
}
