package dev.kestrel.eval.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The route's suggestion in an evaluation session (main spec 18.8 and 22.5.7; plan 8E). */
class LearningTasksTest {
    // Two verified runs of one route, two ordinary commands, each followed to its finished end, dry on the emulator only.
    @Test
    fun theRouteSuggestionTaskRunsTwiceToItsEnds() {
        val task = LearningTasks.ROUTE_SUGGESTION

        assertEquals(2, task.turns.size)
        assertTrue(task.turns.all { it is Turn.Say && it.until == Until.END && it.ends == Turn.FINISHED })
        assertNull(Turns.problem(task.turns))
        assertEquals(listOf<Check>(RouteSuggestedAndAccepted), task.check)
        assertFalse(task.runsLive)
    }

    // The check passes only on one waiting suggestion that its Accept turned into one private line.
    @Test
    fun theCheckReadsOneSuggestionAcceptedAsOnePrivateLine() {
        assertTrue(RouteSuggestedAndAccepted.passes(mapOf("pending" to "1", "accepted" to "yes", "lines" to "1", "private" to "yes")))
        assertFalse(RouteSuggestedAndAccepted.passes(mapOf("pending" to "0", "accepted" to "no", "lines" to "0", "private" to "no")))
        assertFalse(RouteSuggestedAndAccepted.passes(mapOf("pending" to "1", "accepted" to "yes", "lines" to "1", "private" to "no")))
    }
}
