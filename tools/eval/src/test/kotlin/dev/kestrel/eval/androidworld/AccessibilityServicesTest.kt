package dev.kestrel.eval.androidworld

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, decision 9: Kestrel's service and AndroidWorld's forwarder, both on, and a record when Kestrel's was missing. */
class AccessibilityServicesTest {
    @Test
    fun aSettingWithOnlyTheForwarderBecomesBothJoinedWithAColonAndCountsAsRestored() {
        val change = AccessibilityServices.both(AccessibilityServices.FORWARDER, forwarderInstalled = true)

        assertEquals("${AccessibilityServices.FORWARDER}:${AccessibilityServices.KESTREL}", change.setting)
        assertTrue(change.restored)
    }

    @Test
    fun aSettingWithBothIsLeftAsItIsAlsoInAndroidsLongForm() {
        val both = "dev.kestrel/dev.kestrel.app.KestrelAccessibilityService:${AccessibilityServices.FORWARDER}"

        val change = AccessibilityServices.both(both, forwarderInstalled = true)

        assertEquals(both, change.setting)
        assertFalse(change.restored)
    }

    @Test
    fun anUnsetSettingGetsKestrelsServiceAloneWithoutTheForwarder() {
        val change = AccessibilityServices.both("null", forwarderInstalled = false)

        assertEquals(AccessibilityServices.KESTREL, change.setting)
        assertTrue(change.restored)
    }
}
