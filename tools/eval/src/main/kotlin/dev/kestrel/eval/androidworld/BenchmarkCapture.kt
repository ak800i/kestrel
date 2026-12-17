package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.EgressSetup
import dev.kestrel.eval.egress.Pcapdroid
import dev.kestrel.eval.egress.PcapdroidKeys
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * PCAPdroid's capture of a benchmark trial on kestrel-aw (plan 9B, decision 6, amendment A48), which `open` starts and
 * `close` stops, in two processes: unlike a series' capture, it captures every UID, because the trial's report records
 * the other apps too, and its state lives in the trial's restores ([DeviceRestore.Capture]). AndroidWorld empties the
 * device's shared storage between tasks, so the capture never lives there: PCAPdroid streams it in its `tcp_exporter` mode
 * to the device's loopback, which `adb reverse` joins to a collector on this computer ([CaptureCollector]), and the
 * collector writes it into the trial's egress folder as `capture-<stamp>.pcap` as it comes. [stop] ends the stream and
 * records whether the capture is complete: a stream that ended before its stop, a PCAPdroid that no longer captured, or a
 * file without a whole PCAP header makes it incomplete, and the egress gate takes no incomplete capture.
 */
class BenchmarkCapture(
    private val device: Device,
    private val clock: Clock,
    private val keys: PcapdroidKeys,
    private val collectors: CaptureCollectors,
) {
    /** Whether PCAPdroid's capture service runs, which a probe needs (decision 27, B3). */
    fun running(): Boolean = EgressSetup.running(device)

    /**
     * Starts a capture into [egress]'s `capture-<stamp>.pcap`: its collector, then [push] records how to stop it, then the
     * port's reverse and PCAPdroid's stream, which the collector must take.
     */
    fun start(stamp: String, egress: Path, push: (DeviceRestore.Capture) -> Unit) {
        val key = key()
        if (running()) throw Refusal("PCAPdroid already captures on ${device.serial}; close the trial that started it first (scripts\\eval.ps1 androidworld close).")
        val pcap = Files.createDirectories(egress).resolve(pcapName(stamp))
        val stateFile = CollectorState.fileOf(pcap)
        val pid = collectors.start(pcap, stateFile, pcap.resolveSibling(pcap.fileName.toString().removeSuffix(".pcap") + ".collector.log"))
        val listening = waitForState(stateFile) { true }
        if (listening == null || listening.phase != CollectorState.LISTENING) {
            collectors.end(pid)
            throw IllegalStateException("The capture's collector did not listen on this computer (${listening?.reason ?: listening?.phase ?: "no state"}).")
        }
        val port = listening.port
        push(DeviceRestore.Capture(stamp, port, pid))
        device.reverse(port)
        EgressSetup.control(device, key, "start", " -e pcap_dump_mode tcp_exporter -e collector_host 127.0.0.1 -e collector_port $port -e dump_extensions true -e ip_mode both -e auto_block_private_dns true")
        if (!waitFor(true)) throw IllegalStateException("PCAPdroid's capture did not start on ${device.serial}.")
        device.idempotent("input keyevent KEYCODE_HOME")
        val streaming = waitForState(stateFile) { it.phase != CollectorState.LISTENING }
        if (streaming?.phase != CollectorState.STREAMING) throw IllegalStateException("PCAPdroid's stream did not reach the capture's collector (${streaming?.reason ?: streaming?.phase ?: "no state"}).")
    }

    /**
     * Stops the capture of [capture] in [egress]: PCAPdroid's stream, its collector and the port's reverse, and then
     * records in the collector's state whether the capture is complete ([complete] reads it).
     */
    fun stop(capture: DeviceRestore.Capture, egress: Path) {
        val pcap = egress.resolve(pcapName(capture.stamp))
        val stateFile = CollectorState.fileOf(pcap)
        val problems = mutableListOf<String>()
        val before = CollectorState.read(stateFile)
        if (before == null || before.ended) problems.add("its stream had ended before the stop (${before?.reason ?: before?.phase ?: "no collector state"})")
        if (running()) {
            EgressSetup.control(device, key(), "stop")
            if (!waitFor(false)) throw IllegalStateException("PCAPdroid's capture did not stop on ${device.serial}.")
            device.idempotent("input keyevent KEYCODE_HOME")
        } else {
            problems.add("PCAPdroid no longer captured at the stop")
        }
        val after = waitForState(stateFile) { it.ended }
        if (collectors.alive(capture.pid)) {
            collectors.end(capture.pid)
            problems.add("its collector did not end with the stream")
        }
        device.removeReverse(capture.port)
        if (after != null && after.phase == CollectorState.FAILED) problems.add("its collector failed: ${after.reason}")
        val size = if (Files.isRegularFile(pcap)) Files.size(pcap) else -1L
        if (size < PCAP_HEADER) problems.add(if (size < 0) "its file is missing" else "its file holds $size bytes, less than a PCAP header")
        val state = after ?: CollectorState(capture.port, capture.pid, CollectorState.FAILED, reason = "no collector state")
        CollectorState.write(stateFile, state.copy(complete = problems.isEmpty(), problems = problems.distinct()))
    }

    private fun key(): String {
        val key = keys.get(device.serial)
        if (key == null || !Dumps.packageListed(device.read("pm list packages ${Pcapdroid.PACKAGE}"), Pcapdroid.PACKAGE)) {
            throw Refusal("PCAPdroid is not set up on ${device.serial}; run scripts\\eval.ps1 egress-setup --device ${device.serial} first (plan 9B, decision 27, B1).")
        }
        return key
    }

    private fun waitFor(state: Boolean): Boolean {
        repeat(10) {
            if (running() == state) return true
            clock.sleep(1.seconds)
        }
        return false
    }

    // The collector's state once [done] holds for it, read every second for at most 30 s; the last state read otherwise.
    private fun waitForState(file: Path, done: (CollectorState) -> Boolean): CollectorState? {
        var state: CollectorState? = null
        repeat(STATE_TRIES) {
            state = CollectorState.read(file)
            if (state?.let(done) == true) return state
            clock.sleep(1.seconds)
        }
        return state
    }

    companion object {
        /** The bytes of a PCAP file's global header, which every whole capture starts with. */
        const val PCAP_HEADER = 24L
        private const val STATE_TRIES = 30

        fun pcapName(stamp: String) = "capture-$stamp.pcap"

        /**
         * The verdicts of every capture in [egress]: each `capture-<stamp>.pcap` with its collector's state, and each state
         * with its file, as "<name>: <problem>" for each capture that is not complete.
         */
        fun incomplete(egress: Path): List<String> {
            if (!Files.isDirectory(egress)) return emptyList()
            val names = Files.list(egress).use { files -> files.map { it.fileName.toString() }.toList() }
            val stamps = names.mapNotNull { CAPTURE.matchEntire(it)?.groupValues?.get(1) }.toSortedSet()
            return stamps.flatMap { stamp ->
                val pcap = egress.resolve(pcapName(stamp))
                val state = CollectorState.read(CollectorState.fileOf(pcap))
                when {
                    state == null -> listOf("${pcap.fileName}: no collector recorded it, so it is not known to be whole")
                    state.complete == null -> listOf("${pcap.fileName}: its capture was not stopped")
                    !state.complete -> state.problems.map { "${pcap.fileName}: $it" }
                    else -> emptyList()
                }
            }
        }

        private val CAPTURE = Regex("capture-(.+?)(?:\\.pcap|\\.collector\\.json)")
    }
}
