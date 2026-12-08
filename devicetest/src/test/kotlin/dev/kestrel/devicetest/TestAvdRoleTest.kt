package dev.kestrel.devicetest

import dev.kestrel.testavds.AvdRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TestAvdRoleTest {
    @Test
    fun theRoleComesFromTheScriptsArgumentAndNoneMeansAPhone() {
        assertEquals(AvdRole.OWNER, TestAvdRole.of("owner"))
        assertEquals(AvdRole.CLEAN, TestAvdRole.of("clean"))
        assertNull(TestAvdRole.of(null))
        assertEquals("kestrelAvdRole names no AVD role: kestrel-api37b", runCatching { TestAvdRole.of("kestrel-api37b") }.exceptionOrNull()?.message)
    }

    @Test
    fun aCleanTestRunsOnEveryTestAvdAndAnOwnersTestOnlyOnTheOwnersAvd() {
        assertNull(TestAvdRole.refusal(AvdRole.OWNER, AvdRole.CLEAN))
        assertNull(TestAvdRole.refusal(AvdRole.CLEAN, AvdRole.CLEAN))
        assertNull(TestAvdRole.refusal(AvdRole.OWNER, AvdRole.OWNER))
        assertEquals("Only on the owner's AVD, kestrel-api37", TestAvdRole.refusal(AvdRole.CLEAN, AvdRole.OWNER))
    }

    @Test
    fun noTestThatNeedsATestAvdRunsOnAPhone() {
        for (needs in AvdRole.entries) assertNotNull(TestAvdRole.refusal(null, needs))
    }
}
