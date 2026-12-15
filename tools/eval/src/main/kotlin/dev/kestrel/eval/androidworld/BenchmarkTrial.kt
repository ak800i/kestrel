package dev.kestrel.eval.androidworld

import java.nio.file.Files
import java.nio.file.Path

/**
 * A trial's folder on the PC (plan 9B, decision 7): `open` writes the trial's benchmark session's ID into [SESSION_FILE],
 * and every later command of the trial reads it from there, so that a new `open` reopens the same session.
 */
class BenchmarkTrial(val folder: Path) {
    /** The trial's session ID, or null before its first `open`. */
    fun session(): String? = folder.resolve(SESSION_FILE).takeIf { Files.exists(it) }?.let { Files.readString(it).trim() }?.ifEmpty { null }

    fun keepSession(id: String) {
        Files.createDirectories(folder)
        Files.writeString(folder.resolve(SESSION_FILE), id + "\n")
    }

    /** Forgets the trial's session once its end closed it, so that no later command reopens it. */
    fun endSession() {
        Files.deleteIfExists(folder.resolve(SESSION_FILE))
    }

    private companion object {
        const val SESSION_FILE = "session.txt"
    }
}
