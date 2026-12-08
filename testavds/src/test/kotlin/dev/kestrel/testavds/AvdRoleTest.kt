package dev.kestrel.testavds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvdRoleTest {
    @Test
    fun aCleanRunRunsOnEveryTestAvdAndAnOwnersRunOnlyOnTheOwnersAvd() {
        assertTrue(AvdRole.OWNER.serves(AvdRole.CLEAN))
        assertTrue(AvdRole.CLEAN.serves(AvdRole.CLEAN))
        assertTrue(AvdRole.OWNER.serves(AvdRole.OWNER))
        assertFalse(AvdRole.CLEAN.serves(AvdRole.OWNER))
    }

    @Test
    fun aRoleIsNamedAsTheRegistryNamesItAndNothingElseIsARole() {
        assertEquals(AvdRole.OWNER, AvdRole.named("owner"))
        assertEquals(AvdRole.CLEAN, AvdRole.named("clean"))
        assertNull(AvdRole.named("Owner"))
        assertNull(AvdRole.named(null))
    }
}
