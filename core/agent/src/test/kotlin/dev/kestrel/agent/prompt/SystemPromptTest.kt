package dev.kestrel.agent.prompt

import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPromptTest {
    @Test
    fun thePromptEqualsItsGoldenFile() {
        val golden = SystemPromptTest::class.java.getResource("/golden/system-prompt.txt")!!.readText()

        assertEquals(golden, SystemPrompt.of(Capabilities.ALL, marked = false) + "\n")
    }

    @Test
    fun thePromptNamesEveryCategoryAndHoldsNothingThatChangesPerTask() {
        Category.ACTIONS.forEach { assertTrue(it.wire, SystemPrompt.of(Capabilities.ALL, marked = false).contains(it.wire)) }
        assertFalse(Regex("""\d{1,2}:\d{2}|20\d\d""").containsMatchIn(SystemPrompt.of(Capabilities.ALL, marked = false)))
        // Plan 8C's section on the owner's instructions took the prompt past 7,500 characters, and plan 8F's skills past 8,500.
        assertTrue(SystemPrompt.of(Capabilities.ALL, marked = false).length in 3_500..9_000)
    }

    // Plan 7A: the prompt names the agent's own markers exactly as the run writes them.
    @Test
    fun thePromptNamesTheChecklistTheSearchTheRecordsAndTheOwnersMessages() {
        for (marker in listOf(Tools.UPDATE_CHECKLIST, Tools.SEARCH_CONVERSATIONS, TaskRequest.CONVERSATION_HEADER, GuidanceText.INDEX_HEADER, GuidanceText.header("").substringBefore(" ("), GuidanceText.skillFileHeader("").substringBefore(" ("))) {
            assertTrue(marker, SystemPrompt.of(Capabilities.ALL, marked = false).contains(marker))
        }
    }

    // Design D13 of sub-project 6: the marked prompt is the prompt with one more bullet right after the rule of the owner's lines.
    @Test
    fun theMarkedPromptEqualsItsGoldenFileAndAddsOnlyTheMarkingBullet() {
        val golden = SystemPromptTest::class.java.getResource("/golden/system-prompt-marked.txt")!!.readText()

        assertEquals(golden, SystemPrompt.of(Capabilities.ALL, marked = true) + "\n")
        val lines = SystemPrompt.of(Capabilities.ALL, marked = true).lines()
        val rule = lines.indexOfFirst { it.startsWith("- The owner's own words are the quoted words on a line that starts") }
        assertEquals(SystemPrompt.of(Capabilities.ALL, marked = false).lines(), lines.filterIndexed { index, _ -> index != rule + 1 })
        assertTrue(lines[rule + 1], lines[rule + 1].startsWith("- In that data, Kestrel writes \u02C6 in place of every space"))
    }

    // Plan 9B, R2-7: with "Use data tools" off, the prompt equals its own golden files, names no data tool and no intent
    // tool, and sends the model to the browser's address bar; every sentence that names one is rendered from Capabilities.
    @Test
    fun theScreenOnlyPromptEqualsItsGoldenFilesAndNamesNoDataOrIntentTool() {
        val screenOnly = Capabilities(dataTools = false)
        for ((marked, file) in listOf(false to "/golden/system-prompt-screen-only.txt", true to "/golden/system-prompt-screen-only-marked.txt")) {
            val prompt = SystemPrompt.of(screenOnly, marked)
            assertEquals(SystemPromptTest::class.java.getResource(file)!!.readText(), prompt + "\n")
            for (tool in Tools.DATA_AND_INTENT) assertFalse(tool, Regex("\\b$tool\\b").containsMatchIn(prompt))
            assertFalse(prompt.contains("data tool"))
            assertTrue(prompt.contains("open a browser with ${Tools.OPEN_APP} and type the address into its address bar"))
        }
        val full = SystemPrompt.of(Capabilities.ALL, marked = false)
        assertTrue(Tools.DATA_AND_INTENT.all { full.contains(it) || it in NOT_NAMED_IN_THE_PROMPT })
    }

    // The rule that tells the owner's words from data names every opening of the owner's lines, in quotes.
    @Test
    fun theUntrustedTextRuleNamesEveryOpeningOfTheOwnersLines() {
        val rule = SystemPrompt.of(Capabilities.ALL, marked = false).lines().single { it.startsWith("- The owner's own words are the quoted words on a line that starts") }

        for (marker in OwnerLines.MARKERS) assertTrue(marker, rule.contains("\"$marker\""))
    }

    companion object {
        // The data and intent tools that the full prompt does not name, which only their own descriptions describe.
        private val NOT_NAMED_IN_THE_PROMPT = Tools.DATA_AND_INTENT - setOf(
            Tools.LIST_NOTIFICATIONS, Tools.SEARCH_CONVERSATIONS, Tools.OPEN_URL, Tools.OPEN_DEEP_LINK, Tools.OPEN_SETTINGS, Tools.ADD_CONTACT, Tools.DELETE_CONTACT,
        )
    }
}
