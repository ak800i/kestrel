package dev.kestrel.app.debug

import android.content.ContentResolver
import android.provider.Settings

/**
 * This boot's count, which Android raises at every boot (`Settings.Global.BOOT_COUNT`), read in one place for the debug
 * hooks' claims ([ButtonClaims]) and the evaluation clock policy's deadlines ([PolicyClock]).
 */
internal object DeviceBoot {
    fun count(resolver: ContentResolver): Int? = count { Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1) }

    /**
     * The count that [read] gives, or null when the phone keeps none or no number, or refuses Kestrel the read with a
     * SecurityException (the review of plan 9C's round 5): every user then treats the boot as one that cannot be named,
     * which fails closed, and nothing throws.
     */
    fun count(read: () -> Int): Int? = try {
        read().takeIf { it >= 0 }
    } catch (_: SecurityException) {
        null
    }
}
