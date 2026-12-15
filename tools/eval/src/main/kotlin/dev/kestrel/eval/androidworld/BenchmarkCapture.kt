package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.Capture
import dev.kestrel.eval.egress.EgressSetup
import dev.kestrel.eval.egress.Pcapdroid
import dev.kestrel.eval.egress.PcapdroidKeys
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * PCAPdroid's capture of a benchmark trial on kestrel-aw (plan 9B, decision 6), which `open` starts and `close` stops, in
 * two processes: unlike a series' [Capture], it captures every UID, because the trial's gate judges the other apps too,
 * and its state lives in the trial's restores ([DeviceRestore.Capture]). [stop] pulls the file into the trial's egress
 * folder as `capture-<stamp>.pcap`, where `egress-check` judges it, and deletes it on the device.
 */
class BenchmarkCapture(private val device: Device, private val clock: Clock, private val keys: PcapdroidKeys) {
    /** Whether PCAPdroid's capture service runs, which a probe needs (decision 27, B3). */
    fun running(): Boolean = EgressSetup.running(device)

    /** Starts a capture into `kestrel-aw-<stamp>.pcap`, after [push] recorded how to stop it. */
    fun start(stamp: String, push: (DeviceRestore.Capture) -> Unit) {
        val key = key()
        if (running()) throw Refusal("PCAPdroid already captures on ${device.serial}; close the trial that started it first (scripts\\eval.ps1 androidworld close).")
        val file = "kestrel-aw-$stamp.pcap"
        push(DeviceRestore.Capture("${Capture.FOLDER}/$file", stamp))
        EgressSetup.control(device, key, "start", " -e pcap_dump_mode pcap_file -e pcap_name $file -e dump_extensions true -e ip_mode both -e auto_block_private_dns true")
        if (!waitFor(true)) throw IllegalStateException("PCAPdroid's capture did not start on ${device.serial}.")
        device.idempotent("input keyevent KEYCODE_HOME")
    }

    /** Stops the capture of [capture], pulls its file into [egress] and deletes it on the device. */
    fun stop(capture: DeviceRestore.Capture, egress: Path) {
        if (running()) {
            EgressSetup.control(device, key(), "stop")
            if (!waitFor(false)) throw IllegalStateException("PCAPdroid's capture did not stop on ${device.serial}.")
            device.idempotent("input keyevent KEYCODE_HOME")
        }
        if (waitStill(capture.remote)) device.pull(capture.remote, Files.createDirectories(egress).resolve("capture-${capture.stamp}.pcap"))
        device.idempotent("rm -f ${capture.remote}")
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

    // Whether the file is there and its size stayed the same for 2 s, at most 30 s; PCAPdroid writes it after the stop.
    private fun waitStill(remote: String): Boolean {
        var last = -2L
        repeat(15) {
            val size = device.read("stat -c %s $remote 2>/dev/null || echo -1").joinToString("").trim().toLongOrNull() ?: -1L
            if (size == last) return size > 0
            last = size
            clock.sleep(2.seconds)
        }
        throw IllegalStateException("PCAPdroid's capture file did not stop growing on ${device.serial}.")
    }
}
