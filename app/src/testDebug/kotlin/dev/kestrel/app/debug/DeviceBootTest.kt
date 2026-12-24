package dev.kestrel.app.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceBootTest {
    // The review of plan 9C's round 5: a phone that refuses Kestrel the read of its boot count has a boot that cannot be
    // named, as one that keeps no count, so the clock policy grants nothing and the hooks' claims stay in one process.
    @Test fun aRefusedReadOrNoCountNamesNoBoot() {
        assertNull(DeviceBoot.count { throw SecurityException("not readable") })
        assertNull(DeviceBoot.count { -1 })
        assertEquals(7, DeviceBoot.count { 7 })
    }
}
