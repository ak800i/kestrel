package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.PcapBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** Plan 9B, decision 6 (C1): a trial's egress gate over its captures, Kestrel's record of its open and the benchmark's allowlist. */
class BenchmarkEgressTest {
    private val trial: Path = Files.createTempDirectory("aw-trial")
    private val allowlist: Path = trial.resolve("egress-allowlist.json")

    private fun capture(name: String, kestrelHost: String, otherAddress: String) {
        Files.write(
            trial.resolve(BenchmarkEgress.FOLDER).resolve(name),
            PcapBuilder().apply {
                tcp("10.215.173.1", 40001, "140.82.112.3", 443, PcapBuilder.clientHello(kestrelHost), KESTREL)
                tcp("10.215.173.1", 40002, otherAddress, 8554, byteArrayOf(1), 10150)
            }.bytes(),
        )
    }

    @Test
    fun aTrialWhoseCapturesHoldOnlyAllowedDestinationsPasses() {
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, listOf("api.githubcopilot.com"), emptyList()))
        Files.writeString(allowlist, """{"destinations":["10.0.2.2"]}""")
        capture("capture-1.pcap", "api.githubcopilot.com", "10.0.2.2")

        val judged = BenchmarkEgress.judge(trial, allowlist)

        BenchmarkEgress.gate(judged)
        assertEquals(listOf("capture-1.pcap"), judged.map { it.first })
    }

    @Test
    fun aKestrelHostOutsideItsAllowlistAndAnotherUidOutsideTheBenchmarksFailWithTheUidAndDestination() {
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, listOf("api.githubcopilot.com"), emptyList()))
        Files.writeString(allowlist, """{"destinations":["10.0.2.2"]}""")
        capture("capture-1.pcap", "example.org", "203.0.113.9")

        val failed = assertThrows(EgressFailed::class.java) { BenchmarkEgress.gate(BenchmarkEgress.judge(trial, allowlist)) }

        assertTrue(failed.message, failed.message!!.contains("capture-1.pcap: UID 10150 to 203.0.113.9 (203.0.113.9) port 8554"))
        assertTrue(failed.message, failed.message!!.contains("capture-1.pcap: example.org is not on the allowlist"))
    }

    @Test
    fun aTrialWithoutItsRecordACaptureOrTheBenchmarksAllowlistIsRefused() {
        assertThrows(Refusal::class.java) { BenchmarkEgress.judge(trial, allowlist) }
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, emptyList(), emptyList()))
        assertThrows(Refusal::class.java) { BenchmarkEgress.judge(trial, allowlist) }
        Files.writeString(allowlist, """{"destinations":[]}""")
        assertThrows(Refusal::class.java) { BenchmarkEgress.judge(trial, allowlist) }
    }

    @Test
    fun aSetupsTrialWithoutTheBenchmarksAllowlistRecordsTheOtherUidsAndATrialsIsRefused() {
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, listOf("api.githubcopilot.com"), emptyList()))
        capture("capture-1.pcap", "api.githubcopilot.com", "203.0.113.9")
        for ((kind, recorded) in listOf("setup" to true, "smoke" to false)) {
            Files.writeString(
                trial.resolve(BenchmarkManifest.FILE),
                """{"kind":"$kind","kestrel":{"commit":"${"0".repeat(40)}","apkSha256":"${"a".repeat(64)}","configuration":"a","overrides":""" +
                    """{"mode":"full-auto","screenshots":"all","testMode":"off","dataTools":"on"},"limits":{"minutes":60,"credits":"none"}}}""",
            )
            if (recorded) {
                assertEquals(mapOf("UID 10150 203.0.113.9 port 8554" to 1), BenchmarkEgress.judge(trial, allowlist).single().second.others)
            } else {
                assertThrows(Refusal::class.java) { BenchmarkEgress.judge(trial, allowlist) }
            }
        }
    }

    @Test
    fun aProbesTrialWithoutTheBenchmarksAllowlistJudgesKestrelAndRecordsTheOtherUids() {
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, listOf("api.githubcopilot.com"), emptyList()))
        Files.writeString(
            trial.resolve(BenchmarkManifest.FILE),
            """{"kind":"probe","kestrel":{"commit":"${"0".repeat(40)}","apkSha256":"${"a".repeat(64)}","configuration":"a","overrides":""" +
                """{"mode":"full-auto","screenshots":"all","testMode":"off","dataTools":"on"},"limits":{"minutes":60,"credits":"none"}}}""",
        )
        capture("capture-1.pcap", "api.githubcopilot.com", "203.0.113.9")

        val judged = BenchmarkEgress.judge(trial, allowlist)

        BenchmarkEgress.gate(judged)
        assertEquals(mapOf("UID 10150 203.0.113.9 port 8554" to 1), judged.single().second.others)
    }

    private companion object {
        const val KESTREL = 10234
    }
}
