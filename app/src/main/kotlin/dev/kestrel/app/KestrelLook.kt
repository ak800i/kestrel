package dev.kestrel.app

import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat

/**
 * Kestrel's look on its full-screen activities: a light and a dark colour scheme, chosen by Android's dark mode, and system
 * bars whose icons follow the background that Kestrel draws, never Android's mode itself. The screens draw edge to edge, under
 * transparent bars, so bars that followed the mode alone drew white icons over a light screen (release 1.2.1). Every
 * full-screen activity shows its content through [setKestrelContent], the one place of this rule.
 */
internal object KestrelLook {
    private val light: ColorScheme = lightColorScheme()
    private val dark: ColorScheme = darkColorScheme()

    fun colors(night: Boolean): ColorScheme = if (night) dark else light

    /** Whether the system bars draw dark icons over [background]: over a light background they do, over a dark one not. */
    fun darkBarIconsOver(background: Color): Boolean = background.luminance() > LIGHT_LUMINANCE

    private const val LIGHT_LUMINANCE = 0.5f
}

/**
 * Shows [content] in Kestrel's look on the whole window, edge to edge. The window draws the look's background, also behind
 * the transparent bars, and the bars' icons follow that drawn colour, so that they stay readable over it. Android starts the
 * activity again when its dark mode changes, so the mode is read once.
 */
internal fun ComponentActivity.setKestrelContent(content: @Composable () -> Unit) {
    val colors = KestrelLook.colors(resources.configuration.isNightModeActive)
    val darkIcons = KestrelLook.darkBarIconsOver(colors.background)
    WindowCompat.enableEdgeToEdge(window)
    window.setBackgroundDrawable(ColorDrawable(colors.background.toArgb()))
    // With two- or three-button navigation, Android keeps its scrim behind the buttons, in the bars' appearance.
    window.isNavigationBarContrastEnforced = true
    WindowCompat.getInsetsController(window, window.decorView).run {
        isAppearanceLightStatusBars = darkIcons
        isAppearanceLightNavigationBars = darkIcons
    }
    setContent {
        MaterialTheme(colorScheme = colors) {
            // The window draws the background, so nothing else gives text outside a card its colour: Compose's own is black.
            CompositionLocalProvider(LocalContentColor provides colors.onBackground, content = content)
        }
    }
}
