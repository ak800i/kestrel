package dev.kestrel.safety

/**
 * Android's own installer, in which the owner taps Install himself in every mode (D56; spec 12.3): `install_apk` opens an
 * APK only in one of [PACKAGES], every action on whose screens the context rules block.
 */
object AndroidInstaller {
    val PACKAGES: Set<String> = setOf("com.android.packageinstaller", "com.google.android.packageinstaller")

    /** What can stand in front while an installation goes on: the installer, Play Protect's questions and SystemUI. */
    val AROUND: Set<String> = PACKAGES + setOf(ContextRules.PLAY_STORE, AgentFreeApps.PLAY_SERVICES, "com.android.systemui")
}
