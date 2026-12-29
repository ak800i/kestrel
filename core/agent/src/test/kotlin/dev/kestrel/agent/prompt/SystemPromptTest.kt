package dev.kestrel.agent.prompt

import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.tools.Capabilities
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

        assertEquals(golden, SystemPrompt.of(RESTRICTED, marked = false) + "\n")
    }

    @Test
    fun thePromptNamesEveryCategoryAndHoldsNothingThatChangesPerTask() {
        val full = SystemPrompt.of(RESTRICTED, marked = false)
        Category.DECLARED.forEach { assertTrue(it.wire, full.contains(it.wire)) }
        assertFalse(Regex("""\d{1,2}:\d{2}|20\d\d""").containsMatchIn(full))
        // Plan 8C's section on the owner's instructions took the prompt past 7,500 characters, plan 8F's skills past 8,500, plan 9A's
        // alarm rule, which names the clock app that the owner names, past 9,000, and plan 9B's checklist that rides along with
        // an action past 9,100, plan 9B's fix round 2's lines of the vision parse and of repeat past 9,500, and fix round 4's rule of
        // a list's overlapping pages, its marks and its relative dates past 9,700, and A78's marks of a row, a cut text and a
        // popup past 10,000, and A83's one definition of the checklist's fields, which the tools no longer repeat, past 10,300,
        // and A85's rule that a saved name is the owner's whole name past 10,500, and A88's protected category, which names
        // granting Android permissions and leaves out an app's own terms, past 10,700, and 1.3.2's rules for questions and
        // summaries that work by ear past 10,800, and 1.3.3's exact answer of a question past 10,950, and 1.4.0's line on web
        // access past 11,150, and 1.5.0's line on All-files access past 11,350.
        for (capabilities in listOf(RESTRICTED, WEB, Capabilities.ALL)) {
            val length = SystemPrompt.of(capabilities, marked = false).length
            assertTrue(length.toString(), length in 3_500..11_750)
        }
    }

    // Plan 7A: the prompt names the agent's own markers exactly as the run writes them.
    @Test
    fun thePromptNamesTheChecklistTheSearchTheRecordsAndTheOwnersMessages() {
        for (marker in listOf(Tools.UPDATE_CHECKLIST, Tools.SEARCH_CONVERSATIONS, TaskRequest.CONVERSATION_HEADER, GuidanceText.INDEX_HEADER, GuidanceText.header("").substringBefore(" ("), GuidanceText.skillFileHeader("").substringBefore(" ("))) {
            assertTrue(marker, SystemPrompt.of(RESTRICTED, marked = false).contains(marker))
        }
    }

    // Design D13 of sub-project 6: the marked prompt is the prompt with one more bullet right after the rule of the owner's lines.
    @Test
    fun theMarkedPromptEqualsItsGoldenFileAndAddsOnlyTheMarkingBullet() {
        val golden = SystemPromptTest::class.java.getResource("/golden/system-prompt-marked.txt")!!.readText()

        assertEquals(golden, SystemPrompt.of(RESTRICTED, marked = true) + "\n")
        val lines = SystemPrompt.of(RESTRICTED, marked = true).lines()
        val rule = lines.indexOfFirst { it.startsWith("- The owner's own words are the quoted words on a line that starts") }
        assertEquals(SystemPrompt.of(RESTRICTED, marked = false).lines(), lines.filterIndexed { index, _ -> index != rule + 1 })
        assertTrue(lines[rule + 1], lines[rule + 1].startsWith("- In that data, Kestrel writes \u02C6 in place of every space"))
    }

    // D55: web access changes one line of the prompt, which says how to use it, or that it is off and what to do then; without
    // a search service it sends a search to the screen and names no web_search.
    @Test
    fun webAccessChangesOnlyItsOwnLineOfThePrompt() {
        for (marked in listOf(false, true)) {
            val off = SystemPrompt.of(RESTRICTED, marked)
            val changed = listOf(WEB to "web", SEARCH to "web-search").map { (capabilities, file) ->
                val on = SystemPrompt.of(capabilities, marked)
                assertEquals(SystemPromptTest::class.java.getResource("/golden/system-prompt-$file${if (marked) "-marked" else ""}.txt")!!.readText(), on + "\n")
                assertEquals(on.lines().size, off.lines().size)
                on.lines().zip(off.lines()).single { (one, other) -> one != other }
            }

            assertTrue(changed.all { it.first.startsWith("- Web access is on.") })
            assertTrue(changed[0].first.contains("open a search on the screen with open_url"))
            assertFalse(changed[0].first.contains(Tools.WEB_SEARCH))
            assertTrue(changed[1].first.contains(Tools.WEB_SEARCH))
            assertEquals(
                "- Web access is off: web_search and web_fetch are not available. Open a page on the screen with open_url. When only web access would " +
                    "do, tell the owner that he can turn it on in Kestrel's settings under Network access.",
                changed[0].second,
            )
        }
    }

    // D56: All-files access changes one line of the prompt, whatever the web access: how to use the file tools, or that there
    // are none, that Kestrel never asks for them, and where the owner can turn them on.
    @Test
    fun allFilesAccessChangesOnlyItsOwnLineOfThePrompt() {
        for (web in listOf(RESTRICTED, WEB, SEARCH)) {
            for (marked in listOf(false, true)) {
                val on = SystemPrompt.of(web.copy(files = true), marked)
                val (used, off) = on.lines().zip(SystemPrompt.of(web, marked).lines()).single { (one, other) -> one != other }

                assertTrue(Tools.FILES.all { it in used })
                assertEquals(
                    "- All-files access is off: Kestrel has no file tools. Do a task with files on the screen, in the phone's file manager, and never ask the owner for the access. " +
                        "When the file manager is refused or cannot do it, your fail must also say that he can turn the access on in Kestrel's settings under All files access.",
                    off,
                )
                if (web == RESTRICTED) assertEquals(SystemPromptTest::class.java.getResource("/golden/system-prompt-files${if (marked) "-marked" else ""}.txt")!!.readText(), on + "\n")
            }
        }
    }

    // D55: without data tools Kestrel works only through the screen, so its prompt says nothing of web access.
    @Test
    fun thePromptWithoutDataToolsSaysNothingOfWebOrFileAccess() {
        for (marked in listOf(false, true)) {
            val prompts = NetworkAccess.entries.map { SystemPrompt.of(Capabilities.of(dataTools = false, it, webSearch = true, allFiles = true), marked) }

            assertEquals(1, prompts.distinct().size)
            assertFalse(prompts.first().contains("Web access") || prompts.first().contains("All-files access"))
        }
    }

    // Plan 9B, R2-7: with "Use data tools" off, the prompt equals its own golden files, names no data tool and no intent
    // tool, and sends the model to the browser's address bar; every sentence that names one is rendered from Capabilities.
    @Test
    fun theScreenOnlyPromptEqualsItsGoldenFilesAndNamesNoDataOrIntentTool() {
        val screenOnly = Capabilities(dataTools = false)
        for ((marked, file) in listOf(false to "/golden/system-prompt-screen-only.txt", true to "/golden/system-prompt-screen-only-marked.txt")) {
            val prompt = SystemPrompt.of(screenOnly, marked)
            for (tool in Tools.DATA_AND_INTENT) assertFalse(tool, Regex("\\b$tool\\b").containsMatchIn(prompt))
            assertFalse(prompt.contains("data tool"))
            assertTrue(prompt.contains("open a browser with ${Tools.OPEN_APP} and type the address into its address bar"))
            assertEquals(SystemPromptTest::class.java.getResource(file)!!.readText(), prompt + "\n")
        }
        val full = SystemPrompt.of(RESTRICTED, marked = false)
        assertTrue(Tools.DATA_AND_INTENT.all { full.contains(it) || it in NOT_NAMED_IN_THE_PROMPT })
    }

    // Plan 9A, C4: the prompt's rule of the placeholders is the sentence that the checks' classification states, never a copy.
    @Test
    fun thePromptStatesWhereAPlaceholderMayStandInTheChecksOwnSentence() {
        val rule = SystemPrompt.of(RESTRICTED, marked = false).lines().single { it.startsWith("- Typed placeholders such as") }

        assertTrue(rule, rule.contains(RuleStatements.PLACEHOLDER_PLACES))
        assertTrue(rule, rule.contains(RuleStatements.KNOWN_PLACEHOLDERS))
    }

    // The rule that tells the owner's words from data names every opening of the owner's lines, in quotes.
    @Test
    fun theUntrustedTextRuleNamesEveryOpeningOfTheOwnersLines() {
        val rule = SystemPrompt.of(RESTRICTED, marked = false).lines().single { it.startsWith("- The owner's own words are the quoted words on a line that starts") }

        for (marker in OwnerLines.MARKERS) assertTrue(marker, rule.contains("\"$marker\""))
    }

    companion object {
        private val RESTRICTED = Capabilities(dataTools = true)
        private val WEB = Capabilities(dataTools = true, web = true)
        private val SEARCH = Capabilities(dataTools = true, web = true, webSearch = true)

        // The data and intent tools that the full prompt does not name, which only their own descriptions describe.
        private val NOT_NAMED_IN_THE_PROMPT = Tools.DATA_AND_INTENT - setOf(
            Tools.LIST_NOTIFICATIONS, Tools.SEARCH_CONVERSATIONS, Tools.OPEN_URL, Tools.OPEN_DEEP_LINK, Tools.OPEN_SETTINGS, Tools.ADD_CONTACT, Tools.DELETE_CONTACT,
            Tools.SET_ALARM, Tools.SET_TIMER,
        )
    }
}
