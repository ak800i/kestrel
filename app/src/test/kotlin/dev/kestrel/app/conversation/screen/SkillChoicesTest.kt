package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The conversation field's `/` list (main spec 22.6.3 and 22.7.1; plan 8F, Task 4). */
class SkillChoicesTest {
    private val store = CustomizationStore(CustomizationContext.Owner, MemoryRows(), { 1_000L })

    private suspend fun skill(folder: String, name: String = folder, fields: String = "") =
        assertTrue(store.save(OwnEdit(null, "skills/$folder/SKILL.md", "---\nname: $name\ndescription: The $name skill.\n$fields---\nSteps.\n", null)) is ChangeResult.Done)

    // Spec 22.6.3: while the field holds `/` and a prefix without whitespace, the list shows the usable skills that the owner
    // may start whose names start with the prefix, by name; a skill with user-invocable: false and a SKILL.md that is not
    // used are never in it, and any other text lists nothing.
    @Test
    fun theListShowsOnlyUsableUserInvocableSkillsByNameThatStartWithThePrefix() = runTest {
        skill("beta")
        skill("alpine-notes")
        skill("alpha", fields = "disable-model-invocation: true\n")
        skill("almost", fields = "user-invocable: false\n")
        skill("also", name = "other-name")
        val choices = SkillChoices(this, { store.skills.startable() }, { _, error -> throw error }, StandardTestDispatcher(testScheduler))

        choices.load()
        advanceUntilIdle()

        fun listed(field: String) = SkillChoices.matching(choices.skills.value, field).map { it.name }
        assertEquals(listOf("alpha", "alpine-notes", "beta"), listed("/"))
        assertEquals(listOf("alpha", "alpine-notes"), listed("/al"))
        assertEquals(listOf("alpine-notes"), listed("/alpi"))
        assertEquals(listOf("The alpine-notes skill."), SkillChoices.matching(choices.skills.value, "/alpi").map { it.description })
        for (field in listOf("", "al", " /al", "/al ", "/alpha task", "//", "/x")) assertEquals(field, emptyList<String>(), listed(field))
    }
}
