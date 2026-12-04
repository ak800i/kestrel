package dev.kestrel.conversation.goal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A typed `/name task` (main spec 22.6.3; plan 8F, Task 4). */
class SkillStartTest {
    // A start is `/` at the first character, a skill's name, then the end or whitespace and the task; anything else is
    // ordinary text.
    @Test
    fun aStartIsASlashAtTheFirstCharacterAValidNameAndThenTheEndOrWhitespaceAndTheTask() {
        assertEquals(SkillStart("telegram-photos", "yesterday's photos"), SkillStart.parse("/telegram-photos yesterday's photos"))
        assertEquals(SkillStart("a", ""), SkillStart.parse("/a"))
        assertEquals(SkillStart("a", "two\nlines"), SkillStart.parse("/a\ttwo\nlines "))
        // The field's text that starts a skill, ready for its task, starts it.
        assertEquals("/telegram-photos ", SkillStart.typed("telegram-photos"))
        assertEquals(SkillStart("telegram-photos", ""), SkillStart.parse(SkillStart.typed("telegram-photos")))
        for (text in listOf("/Bad x", "/ a", "//x", "/a- x", " /a x", "/", "/a/b x", "/a, x", "/" + "a".repeat(65))) {
            assertNull(text, SkillStart.parse(text))
        }
    }
}
