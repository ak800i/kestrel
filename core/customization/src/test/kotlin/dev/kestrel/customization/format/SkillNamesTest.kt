package dev.kestrel.customization.format

import dev.kestrel.agent.guidance.SkillName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A routine's skill folder name (main spec 22.6.4; plan 8F). */
class SkillNamesTest {
    // Plan 8F, Task 1: lower case, every other character a hyphen, one hyphen for a run, none at the ends, "routine" when
    // nothing is left, -2, -3, … for a taken one, each cut to fit 64 with its suffix (and no hyphen left at the cut), and
    // always a valid name.
    @Test
    fun aSlugIsAValidNameThatNoOtherFolderHas() {
        val long = "Send the weekly report to Anna and the whole team on Viber, then archive it in the shared office fol"
        assertEquals(100, long.length)

        val slugs = listOf(
            SkillNames.slug("Viber late", emptySet()) to "viber-late",
            SkillNames.slug("  Call   Mom! ", emptySet()) to "call-mom",
            SkillNames.slug("Вечер", emptySet()) to "routine",
            SkillNames.slug("Viber late", setOf("viber-late", "viber-late-2")) to "viber-late-3",
            SkillNames.slug(long, emptySet()) to "send-the-weekly-report-to-anna-and-the-whole-team-on-viber-then",
            SkillNames.slug(long, setOf("send-the-weekly-report-to-anna-and-the-whole-team-on-viber-then")) to
                "send-the-weekly-report-to-anna-and-the-whole-team-on-viber-the-2",
        )

        for ((actual, expected) in slugs) {
            assertEquals(expected, actual)
            assertTrue(actual, SkillName.valid(actual))
        }
    }
}
