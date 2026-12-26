package dev.kestrel.eval.androidworld

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The state of a benchmark capture's collector, `capture-<stamp>.collector.json` beside its `capture-<stamp>.pcap`
 * (plan 9B, decision 6, amendment A48): the port that it listens on, its process, its [phase] (`listening`, `streaming`,
 * `ended` once PCAPdroid closed the stream, or `failed` with its [reason]) and the bytes written. [BenchmarkCapture.stop]
 * adds the verdict: [complete] and its [problems]; the egress gate takes only a complete capture.
 */
@Serializable
data class CollectorState(
    val port: Int,
    val pid: Long,
    val phase: String,
    val bytes: Long = 0,
    val reason: String? = null,
    val complete: Boolean? = null,
    val problems: List<String> = emptyList(),
) {
    val ended: Boolean get() = phase == ENDED || phase == FAILED

    companion object {
        const val LISTENING = "listening"
        const val STREAMING = "streaming"
        const val ENDED = "ended"
        const val FAILED = "failed"
        private val JSON = Json { ignoreUnknownKeys = false }

        fun read(file: Path): CollectorState? = if (Files.isRegularFile(file)) JSON.decodeFromString(serializer(), Files.readString(file)) else null

        fun write(file: Path, state: CollectorState) {
            val partial = file.resolveSibling(file.fileName.toString() + ".partial")
            Files.writeString(partial, JSON.encodeToString(serializer(), state))
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }

        /** The state file of the capture [pcap]. */
        fun fileOf(pcap: Path): Path = pcap.resolveSibling(pcap.fileName.toString().removeSuffix(".pcap") + ".collector.json")
    }
}

/**
 * The PC's end of a benchmark capture (plan 9B, decision 6, amendment A48). PCAPdroid on kestrel-aw streams the capture
 * over TCP (its `tcp_exporter` mode) through `adb reverse` to this collector, which writes it into the trial's egress
 * folder as it comes, so that no part of the capture lives on the device, whose shared storage AndroidWorld empties
 * between tasks. It takes one stream on [server] and ends with it; [collect] keeps [CollectorState] in [state] at each
 * change of its phase.
 */
object CaptureCollector {
    /** The longest wait for PCAPdroid's stream after the collector started listening. */
    val ACCEPT_WAIT: Duration = 2.minutes

    fun collect(server: ServerSocket, pcap: Path, state: Path, pid: Long, acceptWait: Duration = ACCEPT_WAIT) {
        val port = server.localPort
        CollectorState.write(state, CollectorState(port, pid, CollectorState.LISTENING))
        var bytes = 0L
        try {
            server.soTimeout = acceptWait.inWholeMilliseconds.toInt()
            server.accept().use { socket ->
                CollectorState.write(state, CollectorState(port, pid, CollectorState.STREAMING))
                Files.newOutputStream(pcap).use { out ->
                    val input = socket.getInputStream()
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        out.flush()
                        bytes += read
                    }
                }
            }
            CollectorState.write(state, CollectorState(port, pid, CollectorState.ENDED, bytes))
        } catch (e: SocketTimeoutException) {
            CollectorState.write(state, CollectorState(port, pid, CollectorState.FAILED, bytes, "no stream came within $acceptWait"))
        } catch (e: IOException) {
            CollectorState.write(state, CollectorState(port, pid, CollectorState.FAILED, bytes, "the stream broke: ${e.message ?: e.javaClass.simpleName}"))
        } finally {
            server.close()
        }
    }

    /** The collector's process: `<pcap> <state>`, listening on a free port of this computer's loopback. */
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "CaptureCollector takes <pcap> <state>." }
        collect(ServerSocket(0, 1, InetAddress.getLoopbackAddress()), Path.of(args[0]), Path.of(args[1]), ProcessHandle.current().pid())
    }

    private const val BUFFER = 64 * 1024
}

/** Starts and ends the collectors of benchmark captures. A seam, so that the tests give their own. */
interface CaptureCollectors {
    /** Starts a collector of [pcap] with its state in [state]; returns its process ID. */
    fun start(pcap: Path, state: Path, log: Path): Long

    /** Whether the collector [pid] still runs. */
    fun alive(pid: Long): Boolean

    /** Ends the collector [pid], with its whole process tree. */
    fun end(pid: Long)
}

/**
 * Collectors as processes of this computer's Java with this tool's class path, which outlive the tool's call that
 * started them: a trial's `open` starts the collector, and its `close`, another call, ends the capture.
 */
object ProcessCollectors : CaptureCollectors {
    override fun start(pcap: Path, state: Path, log: Path): Long {
        val java = ProcessHandle.current().info().command().orElseThrow { IllegalStateException("This process's Java is not known, so no collector can start.") }
        val process = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), CaptureCollector::class.java.name, pcap.toString(), state.toString())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start()
        process.outputStream.close()
        return process.pid()
    }

    override fun alive(pid: Long): Boolean = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

    override fun end(pid: Long) {
        ProcessHandle.of(pid).ifPresent { handle ->
            handle.descendants().forEach { it.destroyForcibly() }
            handle.destroyForcibly()
            handle.onExit().get(10, TimeUnit.SECONDS)
        }
    }
}
