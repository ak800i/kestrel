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
    val BENCHMARK_2 = TestAvd("kestrel-aw2", AvdRole.BENCHMARK, grpcPort = 8556)
    val BENCHMARK_3 = TestAvd("kestrel-aw3", AvdRole.BENCHMARK, grpcPort = 8558)
    val ALL = listOf(OWNER, CLEAN, BENCHMARK, BENCHMARK_2, BENCHMARK_3)
}
