package dev.kestrel.app

import androidx.compose.material3.darkColorScheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The system bars' icons follow the background of Kestrel's screens: dark icons over a light one, light over a dark one. */
class KestrelLookTest {
    @Test
    fun kestrelsLightScreensGetDarkBarIcons() {
        assertTrue(KestrelLook.darkBarIconsOver(KestrelLook.colors.background))
    }

    @Test
    fun aDarkBackgroundGetsLightBarIcons() {
        assertFalse(KestrelLook.darkBarIconsOver(darkColorScheme().background))
    }
}
