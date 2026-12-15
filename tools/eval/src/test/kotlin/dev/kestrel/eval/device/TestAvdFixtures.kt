package dev.kestrel.eval.device

import dev.kestrel.testavds.AvdRole

/**
 * The test AVDs of the repository's registry (scripts\lib\test-avds.json) for the tests that need no file;
 * TestAvdsTest checks that the registry names exactly these.
 */
object TestAvdFixtures {
    val OWNER = TestAvd("kestrel-api37", AvdRole.OWNER)
    val CLEAN = TestAvd("kestrel-api37b", AvdRole.CLEAN)
    val BENCHMARK = TestAvd("kestrel-aw", AvdRole.BENCHMARK, grpcPort = 8554)
    val ALL = listOf(OWNER, CLEAN, BENCHMARK)
}
