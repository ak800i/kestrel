package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.PcapBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** Plan 9B, decision 6 (C1, amendment A39): a trial's egress gate over its captures and Kestrel's record of its open. */
class BenchmarkEgressTest {
    private val trial: Path = Files.createTempDirectory("aw-trial")

    private fun capture(name: String, kestrelHost: String, otherAddress: String) {
        Files.write(
            trial.resolve(BenchmarkEgress.FOLDER).resolve(name),
            PcapBuilder().apply {
                tcp("10.215.173.1", 40001, "140.82.112.3", 443, PcapBuilder.clientHello(kestrelHost), KESTREL)
                tcp("10.215.173.1", 40002, otherAddress, 8554, byteArrayOf(1), 10150)
            }.bytes(),
        )
        whole(name)
    }

    // The collector's state of a capture that its stop found whole.
    private fun whole(name: String, complete: Boolean = true, problems: List<String> = emptyList()) = CollectorState.write(
        CollectorState.fileOf(trial.resolve(BenchmarkEgress.FOLDER).resolve(name)),
        CollectorState(5577, 1, CollectorState.ENDED, 100, complete = complete, problems = problems),
    )

    @Test
    fun aCaptureThatIsNotWholeOrThatNoCollectorRecordedFailsTheGateWithItsName() {
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, listOf("api.githubcopilot.com"), emptyList()))
        capture("capture-1.pcap", "api.githubcopilot.com", "203.0.113.9")
        capture("capture-2.pcap", "api.githubcopilot.com", "203.0.113.9")
        whole("capture-2.pcap", complete = false, problems = listOf("its stream had ended before the stop (ended)"))
        Files.write(trial.resolve(BenchmarkEgress.FOLDER).resolve("capture-3.pcap"), PcapBuilder().bytes())

        val failed = assertThrows(EgressFailed::class.java) { BenchmarkEgress.judge(trial) }

        assertEquals(
            "The trial's egress gate cannot judge a capture that is not whole: capture-2.pcap: its stream had ended before the stop (ended); " +
                "capture-3.pcap: no collector recorded it, so it is not known to be whole (plan 9B, decision 6).",
            failed.message,
        )
    }

    @Test
    fun aKestrelHostOutsideItsAllowlistFailsWithItsCaptureAndHost() {
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, listOf("api.githubcopilot.com"), emptyList()))
        manifest("smoke")
        capture("capture-1.pcap", "example.org", "203.0.113.9")

        val failed = assertThrows(EgressFailed::class.java) { BenchmarkEgress.gate(BenchmarkEgress.judge(trial)) }

        assertEquals("The trial's egress gate failed: capture-1.pcap: example.org is not on the allowlist (plan 9B, decision 6).", failed.message)
    }

    @Test
    fun aTrialWithoutItsRecordOrACaptureIsRefused() {
        assertThrows(Refusal::class.java) { BenchmarkEgress.judge(trial) }
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, emptyList(), emptyList()))
        assertThrows(Refusal::class.java) { BenchmarkEgress.judge(trial) }
    }

    @Test
    fun aTrialsGateJudgesKestrelsUidAloneAndRecordsEveryOtherUidAndAndroidsOwnInItsReport() {
        BenchmarkEgress.record(trial, KestrelEgress(KESTREL, listOf("api.githubcopilot.com"), emptyList()))
        manifest("smoke")
        Files.write(
            trial.resolve(BenchmarkEgress.FOLDER).resolve("capture-1.pcap"),
            PcapBuilder().apply {
                tcp("10.215.173.1", 40001, "140.82.112.3", 443, PcapBuilder.clientHello("api.githubcopilot.com"), KESTREL)
                tcp("10.215.173.1", 40002, "203.0.113.9", 443, PcapBuilder.clientHello("tracker.example.net"), 10150)
                tcp("10.215.173.1", 40003, "192.178.40.6", 443, byteArrayOf(1), -1)
            }.bytes(),
        )
        whole("capture-1.pcap")

        val judged = BenchmarkEgress.judge(trial)

        BenchmarkEgress.gate(judged)
        assertEquals(mapOf("UID -1 192.178.40.6 port 443" to 1, "UID 10150 tracker.example.net port 443" to 1), judged.single().second.others)
        val report = Files.readString(trial.resolve(BenchmarkEgress.FOLDER).resolve("capture-1.txt"))
        assertTrue(report, report.contains("other UID -1 192.178.40.6 port 443 connections=1\n"))
        assertTrue(report, report.contains("host api.githubcopilot.com connections=1"))
    }

    private fun manifest(kind: String) = Files.writeString(
        trial.resolve(BenchmarkManifest.FILE),
        """{"kind":"$kind","kestrel":{"commit":"${"0".repeat(40)}","apkSha256":"${"a".repeat(64)}","configuration":"a","overrides":""" +
            """{"mode":"full-auto","screenshots":"all","testMode":"off","dataTools":"on"},"limits":{"minutes":60,"credits":"none"}}}""",
    )

    private companion object {
        const val KESTREL = 10234
    }
}
