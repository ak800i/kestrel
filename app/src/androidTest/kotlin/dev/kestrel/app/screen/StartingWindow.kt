package dev.kestrel.app.screen

/**
 * An app's starting window in Android's window list. After a cold start, Android shows the app's splash screen as a
 * window of its own until the app has drawn its first frame, and SystemUI then animates it out over the app's window.
 * The accessibility window list shows neither the splash screen nor the end of its animation, so the app's tree is read
 * while a screenshot may still show the splash screen over the app. Android lists the window, marked as exiting during
 * the animation, until the animation ends.
 */
internal object StartingWindow {
    /**
     * Whether [dump], the output of `dumpsys window windows`, lists the starting window of [packageName], such as
     * "  Window #8 Window{d531931 u0 Splash Screen dev.kestrel.testapp EXITING}:". A dump without any window, such as a
     * refusal to dump, is an error: it would otherwise read as a screen without a splash screen.
     */
    fun listed(dump: String, packageName: String): Boolean {
        val windows = dump.lineSequence().filter(WINDOW::containsMatchIn).toList()
        check(windows.isNotEmpty()) { "dumpsys window windows gave no window list (${dump.lineSequence().count()} lines)" }
        val line = Regex("""^\s*Window #\d+ Window\{\S+ u\d+ Splash Screen ${Regex.escape(packageName)}( EXITING)?\}:""")
        return windows.any(line::containsMatchIn)
    }

    // The first line of each window in the dump.
    private val WINDOW = Regex("""^\s*Window #\d+ """)
}
