package dev.kestrel.app.agent.eyes

import dev.kestrel.agent.port.CaptureTarget
import dev.kestrel.agent.port.EyesPort
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A line that two partly overlapping OCR regions both read reaches the agent once (design D20 of sub-project 5). */
class AppEyesTest {
    @Test
    fun aLineReadInTwoOverlappingRegionsComesOnceWithTheHigherScore() {
        val first = OcrLine("Pay now", IntRect(100, 200, 260, 240), 0.91)
        val second = OcrLine("Pay now", IntRect(102, 201, 261, 240), 0.95)
        val below = OcrLine("Cancel", IntRect(100, 300, 220, 340), 0.9)

        assertEquals(listOf(second, below), AppEyes.once(listOf(first, second, below)))
    }

    @Test
    fun aLineCutByARegionsEdgeGivesWayToTheWholeLine() {
        val whole = OcrLine("Pay now", IntRect(100, 200, 260, 240), 0.9)
        val cut = OcrLine("Pay", IntRect(100, 200, 150, 240), 0.99)

        assertEquals(listOf(whole), AppEyes.once(listOf(cut, whole)))
    }

    @Test
    fun theAgentMergesTheLinesThatItKeepsThroughAppEyes() {
        val eyes: EyesPort = AppEyes({ null }, { error("No models in this test") }, { emptySet() }) { _, _ -> }
        val whole = OcrLine("Pay now", IntRect(100, 200, 260, 240), 0.9)
        val cut = OcrLine("Pay", IntRect(100, 200, 150, 240), 0.99)

        assertEquals(listOf(whole), eyes.once(listOf(cut, whole)))
    }

    @Test
    fun aCaptureRefusesAWindowOtherThanTheOneThatWasChecked() {
        val target = CaptureTarget(1, "com.example.notes")
        fun front(id: Int, app: String) = ScreenSnapshot(0, listOf(WindowSummary(id, WindowKind.APPLICATION, app, null, IntRect(0, 0, 1080, 2400), active = true)), emptyList())

        assertNull(AppEyes.refusal(front(1, "com.example.notes"), target, emptySet(), ANY))
        // Another app in front, or the same app's new window, is not what the owner's approval and Kestrel's checks were for.
        assertEquals(AppEyes.MOVED_ON, AppEyes.refusal(front(7, "com.example.other"), target, emptySet(), ANY)?.reason)
        assertEquals(AppEyes.MOVED_ON, AppEyes.refusal(front(2, "com.example.notes"), target, emptySet(), ANY)?.reason)
        assertEquals(AppEyes.HOME, AppEyes.refusal(front(1, "com.example.notes"), target, setOf("com.example.notes"), ANY)?.reason)
        // A screen that the caller's rule no longer lets Kestrel capture, such as one with a Play services window over it.
        assertEquals(AppEyes.MOVED_ON, AppEyes.refusal(front(1, "com.example.notes"), target, emptySet()) { false }?.reason)
    }

    @Test
    fun linesInOtherPlacesOrWithOtherTextsStay() {
        val one = OcrLine("Delete", IntRect(100, 200, 200, 240), 0.9)
        val two = OcrLine("Delete", IntRect(100, 400, 200, 440), 0.9)
        val other = OcrLine("Keep", IntRect(110, 205, 190, 240), 0.9)
        val corner = OcrLine("Delete", IntRect(180, 230, 280, 270), 0.9)

        assertEquals(listOf(one, other, corner, two), AppEyes.once(listOf(one, other, corner, two)))
    }

    private companion object {
        val ANY: (ScreenSnapshot) -> Boolean = { true }
    }
}
