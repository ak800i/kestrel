package dev.kestrel.app.settings

import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.tools.Tools
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "What Kestrel tells the model" on the About page (spec 22.2.1, item 2; plan 8B). */
class ModelBriefingTest {
    @Test
    fun theBriefingHoldsThePromptThatTheSwitchChoosesAndEveryTool() {
        val marked = ModelBriefing.text(marked = true)
        val plain = ModelBriefing.text(marked = false)

        assertTrue(marked.startsWith(SystemPrompt.MARKED))
        assertTrue(plain.startsWith(SystemPrompt.TEXT))
        assertFalse(plain.startsWith(SystemPrompt.MARKED))
        assertTrue(Tools.ALL.all { plain.contains("\n\n${it.name}: ${it.description}\n") })
    }
}
