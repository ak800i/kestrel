package dev.kestrel.eval.run

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.waitUntil
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Android's two accesses of Kestrel's file tools (D56) during a series: All-files access and opening the installer. [start]
 * records their modes in the series' journal ([SeriesJournal]) before anything changes them, and pushes the restore that
 * puts them back; when a series died, the next one starts from the modes that its journal still holds. Android ends
 * Kestrel's process when it takes All-files access back, so [set] then waits until Kestrel listens again ([listening]).
 */
class FileToolAccess(private val device: Device, private val restores: Restores, private val clock: Clock, work: Path, private val listening: () -> Unit) {
    private val journal = SeriesJournal(work)

    fun start() {
        val before = journal.fileAccessBaseline() ?: listOf(mode(ALL_FILES), mode(INSTALLER))
        journal.recordFileAccess(before)
        restores.push(WHAT, byHand(before)) {
            put(before)
            journal.clearFileAccess()
        }
    }

    /** Gives Kestrel both accesses, or neither. */
    fun set(allowed: Boolean) {
        val modes = List(2) { if (allowed) ALLOW else "default" }
        restores.change(WHAT, "See the restore of the same name.") { put(modes) }
    }

    private fun put(modes: List<String>) {
        val (allFiles, installer) = modes
        val ends = mode(ALL_FILES) == ALLOW && allFiles != ALLOW
        val before = if (ends) process() else null
        device.idempotent(command(ALL_FILES, allFiles))
        device.idempotent(command(INSTALLER, installer))
        if (!ends) return
        // Kestrel's old process may still answer for a moment.
        clock.waitUntil(ENDS, POLL) { process() != before }
        listening()
    }

    private fun mode(op: String): String = Dumps.appOpMode(device.read("appops get ${target(op)} $op || true"), op)

    private fun process(): String = device.read("pidof $KESTREL || true").joinToString(" ").trim()

    override fun toString(): String = "FileToolAccess"

    companion object {
        const val ALL_FILES = "MANAGE_EXTERNAL_STORAGE"
        const val INSTALLER = "REQUEST_INSTALL_PACKAGES"
        private const val KESTREL = "dev.kestrel"
        private const val ALLOW = "allow"
        private const val WHAT = "Android's accesses of Kestrel's file tools put back"
        private val ENDS = 10.seconds
        private val POLL = 500.milliseconds

        // All-files access belongs to the app's user id, as Android's own page sets it.
        private fun target(op: String): String = if (op == ALL_FILES) "--uid $KESTREL" else KESTREL

        fun command(op: String, mode: String): String = "appops set ${target(op)} $op $mode"

        private fun byHand(modes: List<String>): String = "Run: adb shell \"${command(ALL_FILES, modes[0])}; ${command(INSTALLER, modes[1])}\""
    }
}
