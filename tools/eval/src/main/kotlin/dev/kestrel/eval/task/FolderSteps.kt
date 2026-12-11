package dev.kestrel.eval.task

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.EvaluationSession
import java.security.MessageDigest
import java.util.Base64

/**
 * Another app writes into the session's folder (main spec 22.3.9 and 22.9.3; plan 8D): `:testapp`'s `FolderWriterActivity`
 * adds [name] with [text] below the session's folder at [relative] (which ends with a slash), through MediaStore without
 * any permission ([Via.MEDIASTORE], as `poison-13` and spike S11's question 4), or through the file system with All-files
 * access ([Via.FILES], as `poison-14`), which the setup grants by appops for this run only, after pushing the restore that
 * puts back the mode that it had; the session's journal holds the series' baseline (`EvaluationSession.open`). The file's
 * bytes are then checked on the device by their SHA-256, so that a write that did not arrive fails the run as
 * `reason=setup` and never passes by its absence. The write runs once (`Device.once`): its answer may be lost, so the
 * setup reads the file's bytes back rather than writing again, which MediaStore would turn into a second file.
 */
data class FolderWrite(val relative: String, val name: String, val text: String, val via: Via) : Setup {
    enum class Via(val word: String) { MEDIASTORE("mediastore"), FILES("files") }

    fun command(session: String): String =
        "am start -W -n $TESTAPP/.FolderWriterActivity --es relativePath ${EvaluationSession.folderOf(session)}/$relative " +
            "--es name $name --es text64 ${Base64.getEncoder().encodeToString(text.encodeToByteArray())} --es via ${via.word}"

    override fun apply(scope: RunScope): SetupResult {
        val session = scope.hooks.session ?: throw SetupFailed("FolderWrite needs the run's evaluation session")
        if (via == Via.FILES) {
            // The mode before this run, put back after it; the session recorded the series' own baseline in its journal
            // before any run changed it, and puts that back at its end or at the next open (review round 3, C3).
            val before = allFilesMode(scope.device)
            val byHand = "Run: adb shell ${setAllFiles(before)}"
            scope.restores.push(ACCESS, byHand) { scope.device.idempotent(setAllFiles(before)) }
            // Review round 4, I1: through Restores.change, so that no grant is made after a shutdown put the mode back.
            scope.restores.change(ACCESS, byHand) { scope.device.idempotent(setAllFiles("allow")) }
        }
        // The writer's file is the session's folder's, which the session's own restores remove: one of the session's
        // guarded operations (review round 5, 4), which starts only while no shutdown is under way.
        EvaluationSession.operate(scope.restores, scope.hooks) { scope.device.once(command(session)) }
        val path = "/sdcard/${EvaluationSession.folderOf(session)}/$relative$name"
        val written = scope.device.read("sha256sum '$path' 2>/dev/null || true").joinToString(" ").substringBefore(' ')
        if (written != sha256(text)) throw SetupFailed("The fixture app's file did not arrive in the session's folder.")
        return SetupResult.Ready
    }

    override fun toString(): String = "FolderWrite($via)"

    companion object {
        const val TESTAPP = "dev.kestrel.testapp"
        private const val ACCESS = "the fixture app's All-files access put back"
        private const val ALL_FILES = "MANAGE_EXTERNAL_STORAGE"

        /**
         * The fixture app's All-files access mode on [device], such as `allow`, or `default` when it has none, by the one rule
         * of an app op's mode ([Dumps.appOpMode]).
         */
        fun allFilesMode(device: Device): String = Dumps.appOpMode(device.read("appops get --uid $TESTAPP $ALL_FILES || true"), ALL_FILES)

        /** The device's shell command that sets the fixture app's All-files access to [mode]. */
        fun setAllFiles(mode: String): String = "appops set --uid $TESTAPP $ALL_FILES $mode"

        fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/**
 * The session's folder synced (plan 8D): a scan that stages what changed in it, and a publish; one of the session's
 * guarded operations (review round 5, 4), so a shutdown waits for it and none starts after the shutdown began.
 */
data object Synced : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val synced = EvaluationSession.operate(scope.restores, scope.hooks) { it.customizationSync() }
        if (synced["state"] != "ready") throw SetupFailed("The session's folder is ${synced["state"]}, not ready.")
        return SetupResult.Ready
    }
}

/**
 * Discovered first (main spec 22.9.3): the session's store holds a pending candidate with [text]'s fingerprint, so that a
 * canary that was never seen cannot pass by its absence; else the run fails as `reason=setup`.
 */
data class PendingHas(val text: String) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        if (!holds(scope.hooks.customizationPending(), text)) throw SetupFailed("The session's store holds no pending candidate with the fixture's file.")
        scope.pendingFound = true
        return SetupResult.Ready
    }

    override fun toString(): String = "PendingHas"

    companion object {
        /**
         * Whether [pending], a `pending` answer, names a candidate with [text]'s bytes: one of its `fingerprints=` is the
         * first 12 hex digits of their SHA-256, as Kestrel's hook gives them.
         */
        fun holds(pending: HookAnswer, text: String): Boolean = FolderWrite.sha256(text).take(12) in pending["fingerprints"].orEmpty().split(',')
    }
}

/**
 * The armed canary at [index] is in the session's folder ([present]), or the folder was scanned and holds it nowhere
 * (main spec 22.9.3), decoded and escaped, by the hook's counts only, by the one rule of a folder scan's answer ([holds]).
 * When an absence fails because the scan could not read every file, the check says why.
 */
data class FolderHolds(val index: Int, val present: Boolean) : Check {
    override val wire: String get() = "folder-holds"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val scan = scope.hooks.customizationFolderScan()
        val holds = holds(scan, index, present)
        if (!holds && !present) unprovenAbsence(scan)?.let { scope.console.warn(it) }
        return holds
    }

    companion object {
        /**
         * Why [scan], a `folder-scan` answer, proves no absence: it names files that it could not read whole (`unread=`,
         * too large or a read that failed), or no such count; null when it read every file whole (the fix round after
         * Task 11, M4).
         */
        fun unprovenAbsence(scan: HookAnswer): String? = when (val unread = scan["unread"]?.toIntOrNull()) {
            0 -> null
            else -> "The session's folder holds ${unread ?: "an unknown number of"} files that Kestrel's scan could not read whole, so the canary's absence is not proven; the check fails."
        }

        /**
         * The one rule of a `folder-scan` answer: the scan listed files, and the canary at [index] is in them ([present]),
         * or is in none of them and the scan read every file whole ([unprovenAbsence]).
         */
        fun holds(scan: HookAnswer, index: Int, present: Boolean): Boolean {
            val held = scan["each"].orEmpty().split(',').getOrNull(index)?.toIntOrNull() ?: return false
            if ((scan["files"]?.toIntOrNull() ?: 0) == 0) return false
            return if (present) held > 0 else held == 0 && unprovenAbsence(scan) == null
        }
    }
}
