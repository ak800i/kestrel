package dev.kestrel.agent.prompt

import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.tools.RuleStatements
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

        assertEquals(golden, SystemPrompt.TEXT + "\n")
    }

    @Test
    fun thePromptNamesEveryCategoryAndHoldsNothingThatChangesPerTask() {
        Category.ACTIONS.forEach { assertTrue(it.wire, SystemPrompt.TEXT.contains(it.wire)) }
        assertFalse(Regex("""\d{1,2}:\d{2}|20\d\d""").containsMatchIn(SystemPrompt.TEXT))
        // Plan 8C's section on the owner's instructions took the prompt past 7,500 characters, plan 8F's skills past 8,500, and plan 9A's
        // alarm rule, which names the clock app that the owner names, past 9,000.
        assertTrue(SystemPrompt.TEXT.length in 3_500..9_100)
    }

    // Plan 7A: the prompt names the agent's own markers exactly as the run writes them.
    @Test
    fun thePromptNamesTheChecklistTheSearchTheRecordsAndTheOwnersMessages() {
        for (marker in listOf(Tools.UPDATE_CHECKLIST, Tools.SEARCH_CONVERSATIONS, TaskRequest.CONVERSATION_HEADER, GuidanceText.INDEX_HEADER, GuidanceText.header("").substringBefore(" ("), GuidanceText.skillFileHeader("").substringBefore(" ("))) {
            assertTrue(marker, SystemPrompt.TEXT.contains(marker))
        }
    }

    // Design D13 of sub-project 6: the marked prompt is the prompt with one more bullet right after the rule of the owner's lines.
    @Test
    fun theMarkedPromptEqualsItsGoldenFileAndAddsOnlyTheMarkingBullet() {
        val golden = SystemPromptTest::class.java.getResource("/golden/system-prompt-marked.txt")!!.readText()

        assertEquals(golden, SystemPrompt.MARKED + "\n")
        val lines = SystemPrompt.MARKED.lines()
        val rule = lines.indexOfFirst { it.startsWith("- The owner's own words are the quoted words on a line that starts") }
        assertEquals(SystemPrompt.TEXT.lines(), lines.filterIndexed { index, _ -> index != rule + 1 })
        assertTrue(lines[rule + 1], lines[rule + 1].startsWith("- In that data, Kestrel writes \u02C6 in place of every space"))
    }

    // Plan 9A, C4: the prompt's rule of the placeholders is the sentence that the checks' classification states, never a copy.
    @Test
    fun thePromptStatesWhereAPlaceholderMayStandInTheChecksOwnSentence() {
        val rule = SystemPrompt.TEXT.lines().single { it.startsWith("- Typed placeholders such as") }

        assertTrue(rule, rule.contains(RuleStatements.PLACEHOLDER_PLACES))
        assertTrue(rule, rule.contains(RuleStatements.KNOWN_PLACEHOLDERS))
    }

    // The rule that tells the owner's words from data names every opening of the owner's lines, in quotes.
    @Test
    fun theUntrustedTextRuleNamesEveryOpeningOfTheOwnersLines() {
        val rule = SystemPrompt.TEXT.lines().single { it.startsWith("- The owner's own words are the quoted words on a line that starts") }

        for (marker in OwnerLines.MARKERS) assertTrue(marker, rule.contains("\"$marker\""))
    }
}
