package dev.kestrel.app.commands

import dev.kestrel.commands.CommandResult
import dev.kestrel.commands.LevelTarget
import dev.kestrel.commands.Outcome
import dev.kestrel.screen.act.ActionMethod
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessCommandsTest {
    private val done = CommandResult(Outcome.DONE, repeatable = true)
    private val lowest = CommandResult(Outcome.DONE, show = PhoneCommandTexts.LOWEST_BRIGHTNESS)

    // A phone's slider at a percent, whose saved brightness [curve] gives.
    private class Phone(var percent: Int, val saves: Boolean = true, val curve: (Int) -> Int) {
        private var saved = curve(percent)

        suspend fun move(wanted: Int) = BrightnessCommands.move(percent, wanted, { saved }) {
            percent = it
            if (saves) saved = curve(it)
            ActionResult.Done(ActionMethod.ACTION)
        }
    }

    // One UI's slider is linear. On Android's curve, kestrel-api37b saved 9 at 30 percent and 1 at 0.
    private val linear = { percent: Int -> percent * 255 / 100 }
    private val curved = { percent: Int -> if (percent <= 50) 1 + percent * percent / 113 else 22 + (percent - 50) * 4 }

    @Test
    fun aLevelAndAChangeMoveTheSliderAndStayOnIt() {
        assertEquals(70, BrightnessCommands.wanted(40, LevelTarget.Level(70)))
        assertEquals(60, BrightnessCommands.wanted(40, LevelTarget.Change(up = true, percent = 20)))
        assertEquals(0, BrightnessCommands.wanted(10, LevelTarget.Change(up = false, percent = 20)))
        assertEquals(100, BrightnessCommands.wanted(90, LevelTarget.Change(up = true, percent = 20)))
    }

    @Test
    fun theLowestBrightnessStaysReadableOnBothCurves() = runTest {
        val oneUi = Phone(60, curve = linear)
        assertEquals(lowest, oneUi.move(0))
        assertEquals(5, oneUi.percent)
        val android = Phone(60, curve = curved)
        assertEquals(lowest, android.move(0))
        assertEquals(35, android.percent)
        assertEquals(lowest, android.move(15))
        assertEquals(35, android.percent)
    }

    @Test
    fun aLowerBrightnessNeverEndsAboveWhereItWas() = runTest {
        val dark = Phone(10, curve = curved)
        assertEquals(lowest, dark.move(0))
        assertEquals(10, dark.percent)
        val darkest = Phone(3, curve = curved)
        assertEquals(lowest, darkest.move(0))
        assertEquals(3, darkest.percent)
    }

    @Test
    fun aBrightnessThatAndroidDoesNotSaveFailsAndAnAppsOwnSliderHasNoLimit() = runTest {
        assertEquals(done, Phone(40, curve = linear).move(100))
        assertEquals(CommandResult(Outcome.DONE, show = PhoneCommandTexts.SAME_BRIGHTNESS), Phone(40, curve = linear).move(40))
        assertEquals(CommandResult(Outcome.FAILED, show = PhoneCommandTexts.BRIGHTNESS_NOT_KEPT), Phone(40, saves = false, curve = linear).move(100))
        var app = 60
        assertEquals(done, BrightnessCommands.move(60, 0, level = null) { app = it; ActionResult.Done(ActionMethod.ACTION) })
        assertEquals(0, app)
    }

    @Test
    fun onOneUiAHighBrightnessGoesThroughTheDisplaySettings() {
        for (wanted in listOf(0, 50, 70)) assertTrue(BrightnessCommands.panelReaches(oneUi = true, from = 40, wanted = wanted))
        for (wanted in listOf(71, 90, 100)) assertFalse(BrightnessCommands.panelReaches(oneUi = true, from = 40, wanted = wanted))
        // Already there: nothing to open.
        assertTrue(BrightnessCommands.panelReaches(oneUi = true, from = 100, wanted = 100))
        assertTrue(BrightnessCommands.panelReaches(oneUi = false, from = 40, wanted = 100))
    }

    @Test
    fun aSmallMoveThatAndroidDoesNotSaveFailsToo() = runTest {
        val notKept = CommandResult(Outcome.FAILED, show = PhoneCommandTexts.BRIGHTNESS_NOT_KEPT)
        assertEquals(notKept, Phone(94, saves = false, curve = linear).move(100))
        assertEquals(notKept, Phone(50, saves = false, curve = curved).move(45))
    }

    @Test
    fun quickSettingsBrightnessSliderIsKnownByItsNameOrTheIdsAroundIt() {
        val panel = WindowSummary(1, WindowKind.SYSTEM, packageName = "com.android.systemui", bounds = IntRect(0, 0, 1080, 2400))
        fun element(key: String, viewId: String, label: String? = null, parent: Int? = null, slider: Boolean = true) = ScreenElement(
            key = key, windowId = 1, parent = parent, packageName = "com.android.systemui", viewId = "com.android.systemui:id/$viewId", label = label,
            bounds = IntRect(0, 100, 1080, 200), slider = slider,
        )
        fun found(vararg elements: ScreenElement) = ScreenTargets.brightnessSlider(ScreenSnapshot(0, listOf(panel), elements.toList()))?.key

        val volume = element("volume", "slider", "Media volume")
        assertEquals("light", found(volume, element("light", "slider", "Display brightness")))
        assertEquals("light", found(element("box", "brightness_slider", slider = false), element("light", "slider", parent = 0)))
        assertNull(found(volume))
    }
}
