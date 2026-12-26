package dev.kestrel.eval.androidworld

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * A change that a benchmark command made on kestrel-aw and that must be put back (plan 9B, Task 3). A trial's `open`,
 * `close` and the probe run in separate processes, so the restores live in the trial's folder ([BenchmarkRestores]),
 * not in a process's memory: `close`, a later `open` or the operator puts the device back after a crash of the PC side.
 */
@Serializable
sealed interface DeviceRestore {
    /** What the restore puts back, for the console. */
    val what: String

    /** The accessibility settings as they were before `open` set both services (decision 9). */
    @Serializable
    @SerialName("accessibility")
    data class Accessibility(val saved: Map<String, String>) : DeviceRestore {
        override val what: String get() = "the accessibility settings as they were before the trial"
    }

    /** The live session as it was before `open` opened it (the live gate). */
    @Serializable
    @SerialName("live")
    data class Live(val before: Boolean) : DeviceRestore {
        override val what: String get() = "the live session ${if (before) "open" else "closed"} again"
    }

    /** PCAPdroid's capture of the trial (decision 6, A48): its stamp, the loopback port of its stream and its collector's process, stopped and kept as `capture-<stamp>.pcap`. */
    @Serializable
    @SerialName("capture")
    data class Capture(val stamp: String, val port: Int, val pid: Long) : DeviceRestore {
        override val what: String get() = "PCAPdroid's capture $stamp stopped and kept"
    }

    /** The device's clock as it was before a probe set AndroidWorld's date ([FrozenDate]). */
    @Serializable
    @SerialName("clock")
    data class Clock(val timeZone: String, val hourFormat: String?) : DeviceRestore {
        override val what: String get() = "the device's automatic time and its time zone back"
    }
}

/** Puts one [DeviceRestore] back on the device. */
fun interface DeviceRestorer {
    fun restore(change: DeviceRestore)
}

/**
 * The restores of a trial in `restores.json` in its folder, a stack: [push] adds a change before it is made, and
 * [runAll] puts them back newest first, removing each from the file once it is back, so that a restore that failed stays
 * for the next `close` or `open`. Every write replaces the file whole.
 */
class BenchmarkRestores(folder: Path) {
    private val file = folder.resolve(FILE)

    fun list(): List<DeviceRestore> = if (Files.isRegularFile(file)) JSON.decodeFromString(SERIALIZER, Files.readString(file)) else emptyList()

    fun push(change: DeviceRestore) = write(list() + change)

    /** Takes [change] off the stack once its owner put it back itself. */
    fun remove(change: DeviceRestore) = write(list() - change)

    /** Puts back every change, newest first; returns the failures by what they put back, which stay in the file. */
    fun runAll(restorer: DeviceRestorer): List<String> {
        val failures = mutableListOf<String>()
        var left = list()
        for (change in left.reversed()) {
            try {
                restorer.restore(change)
                left = left - change
                write(left)
            } catch (e: Exception) {
                failures.add("${change.what}: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        return failures
    }

    private fun write(changes: List<DeviceRestore>) {
        Files.createDirectories(file.parent)
        val partial = file.resolveSibling("$FILE.partial")
        Files.writeString(partial, JSON.encodeToString(SERIALIZER, changes))
        Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val FILE = "restores.json"
        val SERIALIZER = ListSerializer(DeviceRestore.serializer())
        val JSON = Json { prettyPrint = true }
    }
}
