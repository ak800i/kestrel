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
    private var choice = "default"

    private fun answer() =
        "ownerEmails=0 viberSelfChatName=unset whatsappOwnName=unset selfChatAliases=0 datamarking=${if (choice == "on") "on" else "off"} datamarkingChoice=$choice"

    init {
        run.adb.hook("AGENT_SETTINGS") { extras ->
            extras["datamarking"]?.let { choice = mapOf("true" to "on", "false" to "off", "default" to "default").getValue(it) }
            answer()
        }
    }

    @Test
    fun theSwitchIsSetAfterItsRestoreAndTheRestorePutsBackTheChoiceThatItRead() {
        Datamarking(run.hooks, run.restores, run.device.serial).set(true)

        assertEquals("on", choice)
        assertEquals(listOf(emptyMap(), mapOf("datamarking" to "true")), run.adb.hookCalls("AGENT_SETTINGS"))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals("default", choice)

        choice = "on"
        Datamarking(run.hooks, run.restores, run.device.serial).set(false)
        assertEquals("off", choice)
        run.restores.runAll()
        assertEquals("on", choice)
    }

    @Test
    fun aLostAnswerIsReadBackAndNeverSentAgain() {
        run.adb.loseNext("datamarking:s:true")

        Datamarking(run.hooks, run.restores, run.device.serial).set(true)

        assertEquals("on", choice)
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
