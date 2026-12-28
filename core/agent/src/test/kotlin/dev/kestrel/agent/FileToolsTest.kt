package dev.kestrel.agent

import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The file tools in the loop (D56): what each call does, what the owner is asked first, and what the model reads. */
class FileToolsTest {
    private val stop = call("fail", null, null, null, "reason" to "Stop.")

    private fun harness(vararg replies: JsonObject, safety: SafetySettings = SafetySettings(testMode = false), allFiles: Boolean = true, marking: Boolean = false): Harness =
        Harness(Screens.chats(), replies.toList() + stop, AgentSettings(safety, datamarking = marking, allFiles = allFiles))

    private fun file(tool: String, vararg arguments: Pair<String, Any?>) = call(tool, null, null, null, *arguments)

    @Test
    fun withoutTheAccessTheModelReadsWhereTheOwnerCanTurnItOnAndNobodyIsAsked() = runTest {
        val harness = harness(file("list_files", "folder" to "Download"), allFiles = false)

        harness.run("Install the latest APK in Downloads")

        assertTrue(harness.lastRequestText().contains("All-files access is off; the owner can turn it on in Kestrel's settings under All files access."))
        assertTrue(harness.owner.permissions.isEmpty() && harness.owner.handOvers.isEmpty() && harness.owner.asked.isEmpty())
        assertTrue(harness.model.requests.all { request -> request.tools.none { it.name == "list_files" } })
    }

    @Test
    fun anAccessThatTheOwnerTakesBackDuringARoundEndsTheNextCall() = runTest {
        for (tool in listOf("list_files", "read_file", "open_file", "move_file", "delete_file", "install_apk")) {
            val harness = harness(file(tool, "file" to "f1", "name" to "a"))
            harness.data.files.access = false

            harness.run("Delete f1")

            assertTrue(tool, harness.lastRequestText().contains("$tool → failed: All-files access is off; the owner can turn it on in Kestrel's settings under All files access."))
            assertEquals(tool, 0, harness.owner.confirmations.size)
        }
    }
}
