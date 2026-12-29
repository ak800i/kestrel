package dev.kestrel.app.commands

import android.content.Intent
import android.provider.Settings
import dev.kestrel.app.OneUi
import dev.kestrel.commands.CommandResult
import dev.kestrel.commands.LevelTarget
import dev.kestrel.commands.Outcome
import dev.kestrel.commands.Target
import dev.kestrel.commands.text.Strictness
import dev.kestrel.screen.ScreenSession
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.act.GlobalAction
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.SystemUiIds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * The brightness (design spec, Appendix A): the slider named brightness that the screen shows, such as a photo editor's, or
 * else the phone's in Quick Settings, which Kestrel opens and closes, or, for a high brightness on One UI, in the display settings. It needs no permission to
 * change system settings, because the slider is moved as a finger moves it.
 */
internal class BrightnessCommands(environment: CommandEnvironment) {
    private val resolver = environment.context.contentResolver
    private val targets = environment.targets

    suspend fun move(screen: ScreenSession, target: LevelTarget): CommandResult {
        val percent = when (target) {
            is LevelTarget.Step -> null
            is LevelTarget.Level -> target.percent
            is LevelTarget.Change -> target.percent
        }
        if (percent == null || percent !in 0..100) return CommandResult(Outcome.FAILED, say = PhoneCommandTexts.NO_SUCH_BRIGHTNESS)
        val onScreen = shown(screen)
        if (onScreen != null && panelReaches(onScreen, target)) return slide(screen, onScreen, target)
        val percentInSettings = try {
            val slider = onScreen ?: openPanel(screen) ?: return CommandResult(Outcome.FAILED, show = PhoneCommandTexts.NO_BRIGHTNESS_SLIDER)
            if (panelReaches(slider, target)) return slide(screen, slider, target)
            wanted(slider.sliderPercent ?: 0, target)
        } finally {
            withContext(NonCancellable) { screen.actions.global(GlobalAction.DISMISS_SHADE) }
        }
        return inSettings(screen, LevelTarget.Level(percentInSettings))
    }

    // Whether [slider] can take [target]: always, except for One UI's in Quick Settings.
    private fun panelReaches(slider: ScreenElement, target: LevelTarget): Boolean {
        val from = slider.sliderPercent
        return from == null || slider.packageName != SystemUiIds.PACKAGE || panelReaches(OneUi.here, from, wanted(from, target))
    }

    // Moves the slider of the display settings, which Kestrel opens and leaves again with Back.
    private suspend fun inSettings(screen: ScreenSession, target: LevelTarget): CommandResult {
        suspend fun snapshot() = screen.snapshots.current().snapshot
        val before = snapshot().windows.map { it.id }.toSet()
        var opening = true
        var awaited = false
        try {
            if (screen.system.start(Intent(Settings.ACTION_DISPLAY_SETTINGS)) is ActionResult.Failed) {
                opening = false
                return CommandResult(Outcome.FAILED, show = PhoneCommandTexts.NO_BRIGHTNESS_SLIDER)
            }
            val page = DeviceCommands.awaitPage(::snapshot, before)
            awaited = true
            val slider = page?.let {
                withTimeoutOrNull(PANEL_MILLIS) {
                    var slider = shown(screen)
                    while (slider?.windowId != page.id) {
                        delay(POLL_MILLIS)
                        slider = shown(screen)
                    }
                    slider
                }
            } ?: return CommandResult(Outcome.FAILED, show = PhoneCommandTexts.NO_BRIGHTNESS_SLIDER)
            return slide(screen, slider, target)
        } finally {
            withContext(NonCancellable) {
                if (opening) DeviceCommands.backUntilLeft({ snapshot().windows }, before, awaited) { screen.actions.global(GlobalAction.BACK) }
            }
        }
    }

    private suspend fun shown(screen: ScreenSession): ScreenElement? {
        val found = targets.resolve(NAME, TargetKind.SLIDER, Strictness.STRICT) as? Resolution.One ?: return null
        return screen.snapshots.current().snapshot.element(found.element.key)
    }

    // Opens Quick Settings and gives its brightness slider. The panel once stayed without its slider when SystemUI had just
    // started (kestrel-api37b), so it is closed and opened a second time.
    private suspend fun openPanel(screen: ScreenSession): ScreenElement? {
        repeat(PANEL_TRIES) { attempt ->
            if (attempt > 0) screen.actions.global(GlobalAction.DISMISS_SHADE)
            screen.actions.global(GlobalAction.QUICK_SETTINGS)
            withTimeoutOrNull(PANEL_MILLIS) {
                var slider = ScreenTargets.brightnessSlider(screen.snapshots.current().snapshot)
                while (slider == null) {
                    delay(POLL_MILLIS)
                    slider = ScreenTargets.brightnessSlider(screen.snapshots.current().snapshot)
                }
                slider
            }?.let { return it }
        }
        return null
    }

    private suspend fun slide(screen: ScreenSession, slider: ScreenElement, target: LevelTarget): CommandResult {
        val from = slider.sliderPercent ?: return CommandResult(Outcome.FAILED, show = PhoneCommandTexts.NO_BRIGHTNESS_SLIDER)
        val same = ScreenTargets.sameAs(slider)
        // Only the phone's own brightness has a setting to read back, and can make the screen unreadable.
        val level = if (slider.packageName in SYSTEM_PACKAGES) ::setting else null
        return move(from, wanted(from, target), level) { screen.actions.setSlider(slider.key, it, same) }
    }

    // The setting that Android saves, from 1 to 255, a moment after the slider moved.
    private suspend fun setting(): Int? {
        delay(SAVE_MILLIS)
        return Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1).takeIf { it >= 0 }
    }

    companion object {
        /** How the owner names the slider. */
        val NAME = Target.Label("brightness")

        private val SYSTEM_PACKAGES = setOf(SystemUiIds.PACKAGE, "com.android.settings")
        private const val PANEL_TRIES = 2
        private const val PANEL_MILLIS = 4_000L
        private const val POLL_MILLIS = 100L
        private const val SAVE_MILLIS = 500L

        /** The least [setting] of 255 at which the screen stays readable. */
        private const val READABLE = 10

        // From this many points on, a move always changes the setting, also at the flat start of Android's curve, below a
        // readable setting; above it, from the second number on.
        private const val CLEAR_MOVE = 10
        private const val CLEAR_READABLE_MOVE = 3

        // The highest percent that Kestrel sets on One UI's slider in Quick Settings. From about 89 percent on, the button
        // that opens the brightness's details lies over it on the A71, and takes every touch (design spec, Appendix A).
        private const val ONE_UI_PANEL_TOP = 70

        // One UI's slider is linear, so 5 percent is readable there; Android's follows a curve, on which that needs 35.
        private val READABLE_PERCENTS = listOf(5, 20, 35)

        /**
         * Whether Quick Settings' slider, at [from] percent, can go to [wanted]. On One UI ([oneUi]) a higher brightness goes
         * through the display settings, whose slider has nothing over it.
         */
        fun panelReaches(oneUi: Boolean, from: Int, wanted: Int): Boolean = !oneUi || wanted <= ONE_UI_PANEL_TOP || wanted == from

        /** The percent of the slider that [target] asks for from [from]. */
        fun wanted(from: Int, target: LevelTarget): Int = when (target) {
            is LevelTarget.Step -> from
            is LevelTarget.Level -> target.percent
            is LevelTarget.Change -> (if (target.up) from + target.percent else from - target.percent).coerceIn(0, 100)
        }

        /**
         * Moves a slider at [from] percent to [wanted] with [set]. [level] reads the saved brightness after a move, or is null
         * for a slider that is not the phone's. A lower brightness stops where the screen stays readable, and never ends above
         * [from]. A slider that moved while Android saved nothing, as One UI does after an accessibility step (design spec,
         * section 19.1), counts as failed.
         */
        suspend fun move(from: Int, wanted: Int, level: (suspend () -> Int?)?, set: suspend (Int) -> ActionResult): CommandResult {
            if (wanted == from) return CommandResult(Outcome.DONE, show = PhoneCommandTexts.SAME_BRIGHTNESS)
            val before = level?.invoke()
            var at = if (level != null && wanted < from) maxOf(wanted, READABLE_PERCENTS.first()) else wanted
            if (wanted < from && at >= from) return CommandResult(Outcome.DONE, show = PhoneCommandTexts.LOWEST_BRIGHTNESS)
            (set(at) as? ActionResult.Failed)?.let { return CommandResult(Outcome.FAILED, show = it.reason) }
            if (level == null) return CommandResult(Outcome.DONE, repeatable = true)
            var after = level()
            while (wanted < from && after != null && after < READABLE && at < from) {
                at = READABLE_PERCENTS.firstOrNull { it in (at + 1) until from } ?: from
                (set(at) as? ActionResult.Failed)?.let { return CommandResult(Outcome.FAILED, show = it.reason) }
                after = level()
            }
            return when {
                before != null && after == before && abs(at - from) >= (if (before < READABLE) CLEAR_MOVE else CLEAR_READABLE_MOVE) -> CommandResult(Outcome.FAILED, show = PhoneCommandTexts.BRIGHTNESS_NOT_KEPT)
                at != wanted -> CommandResult(Outcome.DONE, show = PhoneCommandTexts.LOWEST_BRIGHTNESS)
                else -> CommandResult(Outcome.DONE, repeatable = true)
            }
        }
    }
}
