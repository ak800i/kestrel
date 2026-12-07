package dev.kestrel.agent

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.PinnedSkill
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 22.9.4's counts of what entered each run's sent requests (plan 8I, Task 3; change 8): the instructions files, the
 * memory entries and the skills, the model's `skill` and `memory` calls, and the tokens of the standing block and of the
 * guidance by the budgets' one token rule; a command's counts over its runs.
 */
class ContextCountsTest {
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")
    private val budgets = GuidanceBudgets.of(ScriptedModel.INFO)

    // A file as it enters a run with nothing in the run's vault: the text whose tokens the run counts.
    private fun entering(file: InstructionFile) = GuidanceText.tokens(GuidanceText.entering(file.path, file.text, Redactor(Vault())).text)

    // 1. An always-on file, a scoped file of the app in front and one fact that the request names, in the first request.
    @Test
    fun aRunCountsItsFilesItsEntryAndItsStandingBlocksTokens() = runTest {
        val always = FakeGuidance.file("always", Applies.Always, "Answer briefly.\n")
        val messenger = FakeGuidance.file("messenger", Applies.Scoped(listOf(GuidanceScope.App(Screens.MESSENGER))), "Saved Messages is mine.\n")
        val facts = MemoryFile("memory/facts.json", "r-facts", "facts", Applies.Always, false, true, listOf(MemoryEntry.Fact("gate code", "blue"), MemoryEntry.Fact("wifi", "kestrel-net")))
        val harness = Harness(Screens.chats(), listOf(fail)).apply {
            guidance.files = listOf(always, messenger)
            guidance.memory = listOf(facts)
        }

        val context = harness.run("What is the gate code?").context

        assertEquals(ContextCounts(files = 2, entries = 1, skills = 0, skillCalls = 0, memoryCalls = 0, standingTokens = entering(always), guidanceTokens = entering(messenger)), context)
        assertTrue(context.standingTokens > 0)
    }

    // 2. Two `skill` calls of one skill, its `SKILL.md` and then its linked file, and a `memory` recall that finds nothing.
    @Test
    fun aSkillLoadedWithItsFileCountsOnceWithBothTextsAndTheCalls() = runTest {
        val docs = FakeGuidance.skill("docs", "Documents.", "See the guide.", links = listOf("guide.md"))
        val harness = Harness(
            Screens.chats(),
            listOf(
                call("skill", null, null, null, "name" to "docs"),
                call("skill", null, null, null, "name" to "docs", "file" to "guide.md"),
                call("memory", null, null, null, "action" to "recall", "query" to "stickers"),
                fail,
            ),
        ).apply {
            guidance.skills = listOf(docs)
            guidance.skillTexts = mapOf(FakeGuidance.linkRevision("docs", "guide.md") to "Read the guide.")
        }

        val context = harness.run("Sort my documents").context

        assertEquals(1, context.skills)
        assertEquals(2, context.skillCalls)
        assertEquals(1, context.memoryCalls)
        assertEquals(0, context.files)
        assertEquals(0, context.entries)
        assertEquals(skillTokens(docs) + fileTokens(docs, "Read the guide."), context.guidanceTokens)
    }

    // 3. An always-on file that does not fit the standing block's budget never entered, so it is not counted.
    @Test
    fun aFileThatTheBudgetLeftOutIsNotCounted() = runTest {
        val always = FakeGuidance.file("always", Applies.Always, "Answer briefly.\n")
        val large = FakeGuidance.file("large", Applies.Always, "Read every word of this line. ".repeat(budgets.instructions))
        val harness = Harness(Screens.chats(), listOf(fail)).apply { guidance.files = listOf(always, large) }

        val context = harness.run("Read my chats").context

        assertEquals(1, context.files)
        assertTrue(context.standingTokens >= entering(always))
        assertTrue(context.standingTokens < entering(large))
        assertFalse(harness.requestText(0).contains("Read every word"))
    }

    // 4. A command of two runs: the sum of their calls, and the largest of each other count.
    @Test
    fun aCommandsCountsSumItsRunsCallsAndTakeTheLargestOfTheRest() {
        val first = ContextCounts(files = 3, entries = 1, skills = 2, skillCalls = 2, memoryCalls = 1, standingTokens = 400, guidanceTokens = 90)
        val second = ContextCounts(files = 1, entries = 4, skills = 1, skillCalls = 3, memoryCalls = 0, standingTokens = 380, guidanceTokens = 150)

        assertEquals(
            ContextCounts(files = 3, entries = 4, skills = 2, skillCalls = 5, memoryCalls = 1, standingTokens = 400, guidanceTokens = 150),
            ContextCounts.ofCommand(listOf(first, second)),
        )
        assertEquals(first, ContextCounts.ofCommand(listOf(first)))
        assertEquals(ContextCounts.NONE, ContextCounts.ofCommand(emptyList()))
    }

    // The tokens of [skill]'s `SKILL.md` as `skill` loads it, and of its linked file's [text].
    private fun skillTokens(skill: PinnedSkill) = GuidanceText.tokens(
        GuidanceText.skillText(GuidanceText.skillHeader(skill.name, skill.version, skill.path), skill.body, skill.links.map { it.file }, budgets.skill, Redactor(Vault())).text,
    )

    private fun fileTokens(skill: PinnedSkill, text: String) =
        GuidanceText.tokens(GuidanceText.skillText(GuidanceText.skillFileHeader(skill.links.single().path), text, emptyList(), budgets.file, Redactor(Vault())).text)
}
