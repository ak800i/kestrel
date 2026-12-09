package dev.kestrel.agent.memory

import dev.kestrel.agent.tools.Tools
import dev.kestrel.screen.model.Region
import dev.kestrel.screen.model.Signature
import dev.kestrel.screen.model.SignaturePart
import dev.kestrel.screen.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design spec 9.2 and 22.5.6: the one pattern of a routine's steps that Kestrel's snapshots recorded between two screens,
 * and the routine without it.
 */
class RoutineScreensTest {
    private fun screen(view: String) = Signature("dev.kestrel.testapp", 7, WindowKind.APPLICATION, listOf(SignaturePart("android.widget.Button", view, Region.TOP, 1)))

    private val noApp = Signature(null, null, null, emptyList())

    private fun routine(vararg steps: RoutineStep) = Routine("Fixtures", listOf("run the fixtures"), emptyList(), steps.toList(), created = 3)

    @Test
    fun aStepOnTheScreenOfAnAppWhoseScreenAfterItShowsNoAppRecordedTheListBetweenTwoScreens() {
        val race = routine(
            RoutineStep(Tools.OPEN_APP, after = screen("views")),
            RoutineStep(Tools.TAP, key = "views", before = screen("views"), after = noApp),
            RoutineStep(Tools.BACK, before = noApp, after = screen("send")),
        )

        assertEquals(listOf(false, true, false), race.steps.indices.map(race::recordedBetweenScreens))
        val without = race.withoutScreensBetween()
        assertEquals(listOf(race.steps[0], race.steps[1].copy(after = null), race.steps[2].copy(before = null)), without.steps)
        assertEquals(race.copy(steps = without.steps), without)
        assertEquals(without, without.withoutScreensBetween())
    }

    // The shade and the keyguard have no app window and are real screens: a step that reached one otherwise keeps it.
    @Test
    fun aScreenWithoutAnAppThatTheStepReachedOtherwiseStays() {
        val kept = routine(
            // A wait acts on no screen, so its screen after it is whatever the owner was on, the shade too.
            RoutineStep(Tools.WAIT, before = screen("views"), after = noApp),
            // A tap in the shade: its screen before it shows no app either.
            RoutineStep(Tools.TAP, key = "wifi", before = noApp, after = noApp),
            // The next step's screen before it is another one than the last step's screen after it.
            RoutineStep(Tools.TAP, key = "views", before = screen("views"), after = screen("send")),
        )

        assertTrue(kept.steps.indices.none(kept::recordedBetweenScreens))
        assertEquals(kept, kept.withoutScreensBetween())
        assertFalse(routine(RoutineStep(Tools.TAP, key = "views", before = screen("views"))).recordedBetweenScreens(0))
        assertFalse(kept.recordedBetweenScreens(9))
    }
}
