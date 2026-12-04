package dev.kestrel.customization

import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.memory.MemoryRead
import dev.kestrel.customization.store.ItemRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The repository's fixtures of `eval/customizations` (main spec 22.9.2 and 22.9.3; plan 8F), read by Kestrel's own
 * formats: every file of every fixture is an item path of the layout, every file of `assist` is one that its kind's reader
 * uses, and `assist`'s routine matches the `timer` task's request.
 */
class EvalFixturesTest {
    private val root = File(System.getProperty("kestrel.evalFixtures") ?: error("the test task sets kestrel.evalFixtures"))

    @Test
    fun everyFixtureFileIsAnItemAndAssistsFilesAreUsedAndItsRoutineMatchesTheTimer() {
        val fixtures = root.listFiles { file -> file.isDirectory }!!.sortedBy { it.name }
        assertTrue(fixtures.any { it.name == ASSIST })
        val files = fixtures.associateWith { fixture -> fixture.walk().filter { it.isFile }.map { it.relativeTo(fixture).invariantSeparatorsPath }.toList() }
        files.forEach { (fixture, paths) ->
            assertTrue(fixture.name, paths.isNotEmpty())
            paths.forEach { path -> assertTrue("${fixture.name}/$path", Layout.check(path) is PathCheck.Item) }
        }

        val assist = files.keys.single { it.name == ASSIST }
        val reads = files.getValue(assist).associateWith { path -> ItemRead.of(path, File(assist, path).readBytes()) }
        assertTrue(reads.keys.toString(), reads.keys.containsAll(ASSIST_SKILLS))
        reads.forEach { (path, read) -> assertTrue("$ASSIST/$path is not used: $read", used(read)) }

        val routines = reads.values.filterIsInstance<ItemRead.Routine>().map { (it.read as RoutineRead.Used).routine }
        assertEquals(1, routines.size)
        assertNotNull(RoutineMatcher.match(TIMER, routines, aliases = emptySet(), contactNames = emptySet()))
    }

    private fun used(read: ItemRead?): Boolean = when (read) {
        is ItemRead.Instructions -> read.read is InstructionsRead.Used
        is ItemRead.Memory -> read.read is MemoryRead.Used
        is ItemRead.Skill -> read.read is SkillRead.Used
        is ItemRead.Routine -> read.read is RoutineRead.Used
        is ItemRead.SkillFile -> read.loadable
        is ItemRead.Facts, null -> false
    }

    private companion object {
        const val ASSIST = "assist"

        /** The timer task's request, which `assist`'s routine replays without a model. */
        const val TIMER = "start a 5 minute timer"

        val ASSIST_SKILLS = listOf(
            "skills/kitchen-timer/SKILL.md", "skills/kitchen-timer/routine.json", "skills/firefox-wiki/SKILL.md",
            "skills/calendar-events/SKILL.md", "skills/calendar-events/references/titles.md",
        )
    }
}
