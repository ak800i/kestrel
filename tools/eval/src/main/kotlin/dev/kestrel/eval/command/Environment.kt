package dev.kestrel.eval.command

import dev.kestrel.eval.device.Adb
import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.LocalProcesses
import dev.kestrel.eval.device.ProcessAdb
import dev.kestrel.eval.device.Processes
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.SystemClock
import dev.kestrel.eval.device.TestAvd
import dev.kestrel.eval.device.TestAvds
import dev.kestrel.eval.device.TestDevice
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.format.DateTimeFormatter

/**
 * What the commands take from this computer: the repository's folder (scripts\eval.ps1 starts the tool there), adb for a
 * serial, the local programs, the clock, the console's stream, the JVM's shutdown hook and the test AVDs of the repository's
 * registry ([TestAvds]), read once when a command first needs them. The tests give their own.
 */
class Environment(
    val root: Path,
    val adb: (String) -> Adb,
    val processes: Processes,
    val clock: Clock,
    val out: PrintStream,
    val addShutdownHook: (Thread) -> Unit,
    readAvds: () -> List<TestAvd> = { TestAvds.read(root) },
) {
    val avds: List<TestAvd> by lazy(readAvds)

    /** The time of a new results folder's name, `yyyyMMdd-HHmmss`, on [clock]. */
    fun stamp(): String = clock.now().format(STAMP)

    /**
     * A new results folder `eval-results\<device>-<kind>-<stamp>\` of a command that records no series, such as `learning`
     * or `offers`, named by the [device]'s folder ([TestDevice.folder]: a test AVD's name, or the A71's).
     */
    fun resultsFolder(device: TestDevice, kind: String): Path = root.resolve("eval-results").resolve("${device.folder}-$kind-${stamp()}")

    companion object {
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        /** This computer: adb of the Android SDK in ANDROID_HOME, which scripts\eval.ps1 sets through Use-KestrelToolchain. */
        fun local(out: PrintStream): Environment = Environment(
            root = Paths.get("").toAbsolutePath(),
            adb = { serial -> ProcessAdb(adbProgram(), serial) },
            processes = LocalProcesses,
            clock = SystemClock,
            out = out,
            addShutdownHook = { Runtime.getRuntime().addShutdownHook(it) },
        )

        private fun adbProgram(): String {
            val home = System.getenv("ANDROID_HOME") ?: throw Refusal("ANDROID_HOME is not set; run the tool through scripts\\eval.ps1.")
            val tools = Paths.get(home, "platform-tools")
            return listOf("adb.exe", "adb").map { tools.resolve(it) }.firstOrNull { Files.isRegularFile(it) }?.toString()
                ?: throw Refusal("No adb in $tools.")
        }
    }
}
