package dev.kestrel.app.settings

import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.Tools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "What Kestrel tells the model" on the About page (spec 22.2.1, item 2; plan 8B). */
class ModelBriefingTest {
    @Test
    fun theBriefingHoldsThePromptThatTheSwitchChoosesAndEveryTool() {
        val marked = ModelBriefing.text(marked = true, Capabilities.ALL)
        val plain = ModelBriefing.text(marked = false, Capabilities.ALL)

        assertTrue(marked.startsWith(SystemPrompt.of(Capabilities.ALL, marked = true)))
        assertTrue(plain.startsWith(SystemPrompt.of(Capabilities.ALL, marked = false)))
        assertFalse(plain.startsWith(SystemPrompt.of(Capabilities.ALL, marked = true)))
        assertTrue(Tools.ALL.all { plain.contains("\n\n${it.name}: ${it.description}\n") })
    }

    // Plan 9B, R2-7: with "Use data tools" off the briefing is what a screen-only round sends.
    @Test
    fun theBriefingFollowsUseDataTools() {
        val screenOnly = Capabilities(dataTools = false)
        val briefing = ModelBriefing.text(marked = false, screenOnly)

        assertTrue(briefing.startsWith(SystemPrompt.of(screenOnly, marked = false)))
        assertTrue(Tools.offered(screenOnly).all { briefing.contains("\n\n${it.name}: ${it.description}\n") })
        assertFalse(briefing.contains("\n\n${Tools.LIST_SMS}: "))
    }

    // D55: the briefing is what a round with the owner's network access sends.
    @Test
    fun theBriefingFollowsNetworkAccess() {
        for ((access, search) in NetworkAccess.entries.flatMap { listOf(it to false, it to true) }) {
            val capabilities = Capabilities.of(dataTools = true, access, search)
            val briefing = ModelBriefing.text(marked = false, capabilities)

            assertTrue(briefing.startsWith(SystemPrompt.of(capabilities, marked = false)))
            assertEquals(access == NetworkAccess.FULL, briefing.contains("\n\n${Tools.WEB_FETCH}: "))
            assertEquals(access == NetworkAccess.FULL && search, briefing.contains("\n\n${Tools.WEB_SEARCH}: "))
        }
    }

    // D56: and what a round sends while Android gives All-files access, or does not.
    @Test
    fun theBriefingFollowsAllFilesAccess() {
        for (allFiles in listOf(false, true)) {
            val briefing = ModelBriefing.text(marked = false, Capabilities.of(dataTools = true, NetworkAccess.RESTRICTED, allFiles = allFiles))

            for (tool in Tools.FILES) assertEquals(tool, allFiles, briefing.contains("\n\n$tool: "))
            assertEquals(!allFiles, briefing.contains("- All-files access is off"))
        }
    }
}
