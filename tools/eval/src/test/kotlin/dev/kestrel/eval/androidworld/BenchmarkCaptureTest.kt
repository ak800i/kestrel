package dev.kestrel.eval.androidworld

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/**
 * Plan 9B, decision 6, amendment A48: a trial's capture streams from PCAPdroid through `adb reverse` to a collector on the
 * PC, so that AndroidWorld's emptying of the device's shared storage cannot take it, and a capture that is not whole
 * fails the trial's close.
 */
class BenchmarkCaptureTest {
    private val world = BenchmarkWorld().apply { manifest() }
    private val egress: Path get() = world.trial.resolve(BenchmarkEgress.FOLDER)

    private fun state(): CollectorState = CollectorState.read(CollectorState.fileOf(egress.resolve("capture-20261215-210000.pcap")))!!

    @Test
    fun aTrialsCaptureStreamsToTheCollectorThroughTheReverseOfItsPortAndWritesNothingOnTheDevice() {
        world.opening().open()

        assertTrue(world.adb.hostCommands.contains(listOf("reverse", "tcp:5577", "tcp:5577")))
        val control = world.adb.commands.single { it.contains("-e action start") }
        assertTrue(control, control.contains("-e pcap_dump_mode tcp_exporter -e collector_host 127.0.0.1 -e collector_port 5577 -e dump_extensions true"))
        assertFalse(control, control.contains("pcap_name") || control.contains("pcap_file"))
        assertEquals(listOf(DeviceRestore.Capture("20261215-210000", 5577, 4000)), BenchmarkRestores(world.trial).list().filterIsInstance<DeviceRestore.Capture>())
        assertEquals(CollectorState.STREAMING, state().phase)
    }

    @Test
    fun anOpenRunsAdbdAsRootBeforeItsCaptureSoThatAndroidWorldDoesNotRestartAdbdUnderTheStream() {
        world.opening().open()

        val host = world.adb.hostCommands
        assertTrue(world.adbdRoot)
        assertTrue(host.toString(), host.indexOf(listOf("root")) in 0 until host.indexOf(listOf("reverse", "tcp:5577", "tcp:5577")))
    }

    @Test
    fun anAdbdThatRunsAsRootAlreadyIsNotRestarted() {
        world.adbdRoot = true

        world.opening().open()

        assertFalse(world.adb.hostCommands.contains(listOf("root")))
    }

    @Test
    fun anAdbdThatDoesNotBecomeRootRefusesTheOpenBeforeTheCapture() {
        world.adb.hostOut = { "" }

        val failure = assertThrows(Exception::class.java) { world.opening().open() }

        assertTrue(failure.message, failure.message!!.contains("did not run as root"))
        assertFalse(world.order.contains("capture:start"))
    }

    @Test
    fun aCloseStopsTheStreamEndsTheReverseAndRecordsTheCaptureWhole() {
        world.opening().open()

        world.opening().close(endTrial = false)

        assertTrue(world.adb.hostCommands.contains(listOf("reverse", "--remove", "tcp:5577")))
        assertEquals(true, state().complete)
        assertEquals(emptyList<String>(), BenchmarkCapture.incomplete(egress))
        assertTrue(world.collectors.running.isEmpty())
    }

    @Test
    fun aStreamThatEndedBeforeTheStopFailsTheCloseAndLeavesTheCaptureIncomplete() {
        world.opening().open()
        world.collectors.streamEnds()
        world.capturing = false

        val failure = assertThrows(IllegalStateException::class.java) { world.opening().close(endTrial = false) }

        assertTrue(failure.message, failure.message!!.contains("The trial's egress capture is not whole"))
        assertTrue(failure.message, failure.message!!.contains("capture-20261215-210000.pcap: its stream had ended before the stop (ended)"))
        assertTrue(failure.message, failure.message!!.contains("capture-20261215-210000.pcap: PCAPdroid no longer captured at the stop"))
        assertEquals(false, state().complete)
        assertTrue(world.adb.hostCommands.contains(listOf("reverse", "--remove", "tcp:5577")))
    }

    @Test
    fun aCaptureWhoseFileIsMissingOrShorterThanAPcapHeaderIsIncomplete() {
        world.collectors.stream = null
        world.opening().open()

        assertThrows(IllegalStateException::class.java) { world.opening().close(endTrial = false) }
        assertEquals(listOf("its file is missing"), state().problems)

        world.collectors.stream = ByteArray(10)
        world.opening().open()
        val second = assertThrows(IllegalStateException::class.java) { world.opening().close(endTrial = false) }
        assertTrue(second.message, second.message!!.contains("its file holds 10 bytes, less than a PCAP header"))
    }

    @Test
    fun theCollectorWritesTheWholeStreamAndEndsWithIt() {
        val pcap = Files.createTempDirectory("aw-collector").resolve("capture-1.pcap")
        val state = CollectorState.fileOf(pcap)
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val sent = ByteArray(200_000) { (it % 251).toByte() }

        val collector = thread { CaptureCollector.collect(server, pcap, state, 42) }
        Socket(InetAddress.getLoopbackAddress(), server.localPort).use { it.getOutputStream().write(sent) }
        collector.join(10_000)

        assertArrayEquals(sent, Files.readAllBytes(pcap))
        assertEquals(CollectorState(server.localPort, 42, CollectorState.ENDED, sent.size.toLong()), CollectorState.read(state))
    }

    @Test
    fun aCollectorThatGetsNoStreamFailsWithItsReason() {
        val pcap = Files.createTempDirectory("aw-collector").resolve("capture-1.pcap")
        val state = CollectorState.fileOf(pcap)

        CaptureCollector.collect(ServerSocket(0, 1, InetAddress.getLoopbackAddress()), pcap, state, 42, acceptWait = 1.seconds)

        assertEquals(CollectorState.FAILED, CollectorState.read(state)!!.phase)
        assertEquals("no stream came within 1s", CollectorState.read(state)!!.reason)
    }

    @Test
    fun aCollectorProcessOutlivesItsStarterTakesOneStreamAndEnds() {
        val folder = Files.createTempDirectory("aw-collector")
        val pcap = folder.resolve("capture-1.pcap")
        val state = CollectorState.fileOf(pcap)

        val pid = ProcessCollectors.start(pcap, state, folder.resolve("capture-1.collector.log"))
        var listening: CollectorState? = null
        repeat(100) { if (listening == null) listening = CollectorState.read(state) ?: run { Thread.sleep(100); null } }
        Socket(InetAddress.getLoopbackAddress(), listening!!.port).use { it.getOutputStream().write(byteArrayOf(1, 2, 3)) }
        repeat(100) { if (ProcessCollectors.alive(pid)) Thread.sleep(100) }

        assertFalse(ProcessCollectors.alive(pid))
        assertEquals(pid, listening!!.pid)
        assertEquals(CollectorState(listening!!.port, pid, CollectorState.ENDED, 3), CollectorState.read(state))
        assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(pcap))
    }
}
