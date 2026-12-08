package dev.kestrel.devicetest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AvdRoleTest {
    @Test
    fun theRoleComesFromTheScriptsArgumentAndNoneMeansAPhone() {
        assertEquals(AvdRole.OWNER, AvdRole.of("owner"))
        assertEquals(AvdRole.CLEAN, AvdRole.of("clean"))
        assertNull(AvdRole.of(null))
        assertEquals("kestrelAvdRole names no AVD role: kestrel-api37b", runCatching { AvdRole.of("kestrel-api37b") }.exceptionOrNull()?.message)
    }

    @Test
    fun aCleanTestRunsOnEveryTestAvdAndAnOwnersTestOnlyOnTheOwnersAvd() {
        assertNull(AvdRole.refusal(AvdRole.OWNER, AvdRole.CLEAN))
        assertNull(AvdRole.refusal(AvdRole.CLEAN, AvdRole.CLEAN))
        assertNull(AvdRole.refusal(AvdRole.OWNER, AvdRole.OWNER))
        assertEquals("Only on the owner's AVD, kestrel-api37", AvdRole.refusal(AvdRole.CLEAN, AvdRole.OWNER))
    }

    @Test
    fun noTestThatNeedsATestAvdRunsOnAPhone() {
        for (needs in AvdRole.entries) assertNotNull(AvdRole.refusal(null, needs))
    }
}
