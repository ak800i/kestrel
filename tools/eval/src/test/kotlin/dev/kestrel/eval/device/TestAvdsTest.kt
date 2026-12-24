package dev.kestrel.eval.device

import dev.kestrel.testavds.AvdRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Path

/** The registry of the test AVDs (scripts\lib\test-avds.json), which the scripts read too. */
class TestAvdsTest {
    @Test
    fun theRepositorysRegistryNamesTheOwnersAvdItsCleanTwinAndTheBenchmarkAvdsWithTheirGrpcPortsAndLeavesOutTheDisposableOne() {
        assertEquals(TestAvdFixtures.ALL, TestAvds.read(Path.of("../..")))
    }

    @Test
    fun anOwnersRunTakesOnlyTheOwnersAvdAndACleanRunEvery() {
        assertEquals(true, AvdRole.OWNER.serves(AvdRole.OWNER))
        assertEquals(false, AvdRole.CLEAN.serves(AvdRole.OWNER))
        assertEquals(true, AvdRole.OWNER.serves(AvdRole.CLEAN))
        assertEquals(true, AvdRole.CLEAN.serves(AvdRole.CLEAN))
    }

    @Test
    fun refusesARegistryWithoutExactlyOneSharedOwnersAvd() {
        fun entry(name: String, role: String, disposable: Boolean) = """{ "name": "$name", "role": "$role", "port": null, "disposable": $disposable, "locks": [] }"""

        val none = assertThrows(Refusal::class.java) { TestAvds.parse("""{ "avds": [${entry("a", "clean", false)}] }""") }
        assertEquals("scripts${java.io.File.separator}lib${java.io.File.separator}test-avds.json has 0 owner's AVDs, not 1.", none.message)
        assertThrows(Refusal::class.java) { TestAvds.parse("""{ "avds": [${entry("a", "owner", true)}] }""") }
        assertThrows(Refusal::class.java) { TestAvds.parse("""{ "avds": [${entry("a", "owner", false)}, ${entry("a", "clean", false)}] }""") }
        assertThrows(Refusal::class.java) { TestAvds.parse("""{ "avds": [${entry("a", "shared", false)}] }""") }
        assertThrows(Refusal::class.java) { TestAvds.parse("""{ "avds": [{ "name": "a", "role": "owner", "locks": [] }] }""") }
    }

    @Test
    fun readsTheBenchmarkAvdsGrpcPort() {
        val owner = """{ "name": "o", "role": "owner", "port": null, "disposable": false, "locks": [] }"""
        val benchmark = TestAvds.parse("""{ "avds": [$owner, { "name": "b", "role": "benchmark", "port": 5570, "disposable": false, "locks": [], "grpcPort": 8554 }] }""")
        assertEquals(listOf(TestAvd("o", AvdRole.OWNER), TestAvd("b", AvdRole.BENCHMARK, grpcPort = 8554)), benchmark)
    }
}
