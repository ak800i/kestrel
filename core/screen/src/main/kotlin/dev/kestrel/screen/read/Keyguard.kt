package dev.kestrel.screen.read

import android.app.KeyguardManager
import android.content.Context

/**
 * Whether the lock screen shows, as `KeyguardManager.isKeyguardLocked` reads it, which a swipe lock screen and Android's
 * Lockdown both show: Kestrel's one reader of the keyguard. Android can report the owner's unlock a moment after
 * USER_PRESENT, and gives a normal app no event when it does. The screen readings of `:app` (`ScreenReadings`) look again
 * after USER_PRESENT for that reason. Closing the shade (`ShadeWindows.closed`) reads it once instead: a late reading there
 * only skips the wait for the shade right after an unlock, and the action then ends after the screen is quiet, as it
 * did before Kestrel waited for the shade. On kestrel-api37b Android refuses to close the shade over the lock screen, so
 * there the reading never decides; it is for devices that take the action there.
 */
fun Context.keyguardLocked(): Boolean = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
