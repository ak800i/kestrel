package dev.kestrel.app

import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat

/**
 * Kestrel's look on its full-screen activities: one colour scheme for their screens, which are light in Android's light
 * and dark mode alike, and system bars whose icons follow that scheme's background, never Android's mode. The screens
 * draw edge to edge, under transparent bars, so bars that followed Android's dark mode drew white icons over a light screen
 * (release 1.2.1). Every full-screen activity shows its content through [setKestrelContent], the one place of this rule.
 */
internal object KestrelLook {
    val colors: ColorScheme = lightColorScheme()

    /** Whether the system bars draw dark icons over [background]: over a light background they do, over a dark one not. */
    fun darkBarIconsOver(background: Color): Boolean = background.luminance() > LIGHT_LUMINANCE

    private const val LIGHT_LUMINANCE = 0.5f
}

/**
 * Shows [content] in Kestrel's look on the whole window, edge to edge. The window draws the look's background, also behind
 * the transparent bars, and the bars' icons follow that drawn colour, so that they stay readable over it.
 */
internal fun ComponentActivity.setKestrelContent(content: @Composable () -> Unit) {
    val colors = KestrelLook.colors
    val darkIcons = KestrelLook.darkBarIconsOver(colors.background)
    WindowCompat.enableEdgeToEdge(window)
    window.setBackgroundDrawable(ColorDrawable(colors.background.toArgb()))
    // With two- or three-button navigation, Android keeps its scrim behind the buttons, in the bars' appearance.
    window.isNavigationBarContrastEnforced = true
    WindowCompat.getInsetsController(window, window.decorView).run {
        isAppearanceLightStatusBars = darkIcons
        isAppearanceLightNavigationBars = darkIcons
    }
    setContent { MaterialTheme(colorScheme = colors, content = content) }
}
