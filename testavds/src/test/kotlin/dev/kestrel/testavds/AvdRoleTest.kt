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
    fun theBenchmarkAvdServesOnlyABenchmarkRunAndABenchmarkRunOnlyIt() {
        val serves = AvdRole.entries.flatMap { role -> AvdRole.entries.map { needs -> "${role.wire}>${needs.wire}=${role.serves(needs)}" } }
        assertEquals(
            listOf(
                "owner>owner=true", "owner>clean=true", "owner>benchmark=false",
                "clean>owner=false", "clean>clean=true", "clean>benchmark=false",
                "benchmark>owner=false", "benchmark>clean=false", "benchmark>benchmark=true",
            ),
            serves,
        )
    }

    @Test
    fun aRoleIsNamedAsTheRegistryNamesItAndNothingElseIsARole() {
        assertEquals(AvdRole.OWNER, AvdRole.named("owner"))
        assertEquals(AvdRole.CLEAN, AvdRole.named("clean"))
        assertEquals(AvdRole.BENCHMARK, AvdRole.named("benchmark"))
        assertNull(AvdRole.named("Owner"))
        assertNull(AvdRole.named(null))
    }
}
