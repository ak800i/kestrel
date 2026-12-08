package dev.kestrel.eval.run

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DocumentsPicker
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.Hooks

/**
 * The sessions' folders that the series makes with the shell (main spec 22.9.1; plan 8D). One durable mutation lease
 * before the first mutation (review rounds 5 and 6, 2): the folder is recorded in the series' journal as prepared, then
 * reserved by Kestrel (`folder-reserve`) inside its one lock of folders' ownership, after the check there, at that moment,
 * that it is apart from the owner's folder, and only then made by one exclusive shell command, which answers `there` when
 * the folder is there already (then it is not the series': its line and its reservation go, and the series stops),
 * `made` when its `mkdir` without `-p` made it (then the journal records it as made), and nothing else otherwise. A result
 * that is unknown, because the answer was lost or the series died, leaves the folder prepared and reserved, and no
 * cleanup ever deletes a prepared folder: the next open drops it only when it is not there, and otherwise stops and
 * reports it. A made folder's reservation and record stay until it is removed: under the same reservation, given back
 * (`folder-unreserve`) only once the folder is gone (review round 3, C1); a series that died leaves both, and the next
 * series removes what it left ([clearLeft]). The owner's choice keeps away from a reserved folder. A folder that Kestrel
 * does not reserve stays with its record, and the series stops. The series never renames a session's folder, so the
 * folder's own name is the only one reserved. Every path goes to the shell quoted, and the deletion is Kestrel's one
 * shell deletion command, `rm -rf -- '<path>'` (`ShellFolders.deletion`), for a session's folder, whose path is canonical.
 */
class SessionFolders(private val device: Device, private val hooks: Hooks, private val journal: SeriesJournal) {
    /** Records [session]'s folder as prepared, reserves it, makes it exclusively, and records it as made. */
    fun make(session: String) {
        val path = EvaluationSession.folderOf(session)
        journal.prepare(session)
        if (hooks.customizationFolderReserve(path)["reserved"] != "yes") {
            throw Refusal("Kestrel did not reserve the session's folder before the series made it: it may overlap the owner's folder, so nothing was made; see the series' journal.")
        }
        device.idempotent("mkdir -p ${quoted(EvaluationSession.FOLDERS)}")
        // Once: a lost answer leaves the result unknown, never a second mkdir.
        when (device.once(makeCommand(path))?.joinToString(" ")?.trim()) {
            MADE -> journal.confirm(session)
            THERE -> {
                hooks.customizationFolderUnreserve(path)
                journal.removeSession(session)
                throw Refusal("The session's folder was there before the series made it, so it is not the series': the series leaves it and stops.")
            }
            else -> throw Refusal("The series' mkdir of the session's folder gave no result: the folder stays prepared and reserved and is never deleted; see the series' journal.")
        }
    }

    /**
     * Opens Android's picker at the session's folder for [session], the session's hooks, and taps it with [picker]: Kestrel
     * records the pick's request with a new generation (`folder-pick`), and adb's shell starts Kestrel's picker activity
     * with them, because Android blocks an activity that a hook would start from the background (plan 8D's amendment of
     * 2026-12-02); the activity opens the picker only while Kestrel still asks for that generation.
     */
    fun pick(session: Hooks, picker: DocumentsPicker) {
        val asked = session.customizationFolderPick()
        val request = asked["request"]?.takeIf { REQUEST.matches(it) }
        val generation = asked["generation"]?.takeIf { GENERATION.matches(it) }
        if (asked["picking"] != "yes" || request == null || generation == null) throw Refusal("Kestrel recorded no pick of the session's folder.")
        // Once: a second start would open a second picker; a lost answer shows in the picker's taps, which then find nothing.
        device.once(pickerCommand(request, generation))
        picker.use()
    }

    /** Removes [session]'s folder under Kestrel's reservation, and forgets it once it is gone; only a folder that the series made. */
    fun remove(session: String) {
        if (session !in journal.sessions()) return
        val path = EvaluationSession.folderOf(session)
        if (hooks.customizationFolderReserve(path)["reserved"] != "yes") {
            throw Refusal("Kestrel did not reserve the session's folder: it may overlap the owner's folder, so the series left it; see the series' journal.")
        }
        device.idempotent("rm -rf -- ${quoted(path)}")
        if (exists(path)) throw Refusal("The session's folder is still there, reserved; see the series' journal.")
        hooks.customizationFolderUnreserve(path)
        journal.removeSession(session)
    }

    /**
     * What a series that died left, by the journal: each made folder is removed; each prepared one is never deleted: when it
     * is not there, its reservation and its line go; when it is there, the series stops and reports it, with its
     * reservation kept, until the operator checked it and removed its line (and the folder, when it is the series').
     */
    fun clearLeft() {
        journal.sessions().forEach(::remove)
        for (session in journal.prepared()) {
            val path = EvaluationSession.folderOf(session)
            if (exists(path)) {
                throw Refusal(
                    "A series that died prepared the session's folder $session and never recorded whether it made it: the folder stays, reserved and " +
                        "never deleted. Check it, remove it by hand if it is the series', then run scripts\\hook.ps1 customization-eval -Do folder-unreserve " +
                        "-Text $path and delete its line from the series' journal.",
                )
            }
            hooks.customizationFolderUnreserve(path)
            journal.removeSession(session)
        }
    }

    private fun exists(path: String): Boolean = device.read("ls -d ${quoted(path)} 2>/dev/null || true").any { it.isNotBlank() }

    override fun toString(): String = "SessionFolders"

    companion object {
        private const val MADE = "made"
        private const val THERE = "there"
        private const val PICKER = "dev.kestrel/dev.kestrel.app.debug.PickerActivity"
        private val REQUEST = Regex("session:[0-9a-f]{32}")
        private val GENERATION = Regex("[0-9a-f]{16}")

        /** The one exclusive mkdir: `there` when the folder is there, `made` when this mkdir made it, `failed` else. */
        fun makeCommand(path: String): String =
            "if [ -e ${quoted(path)} ]; then echo $THERE; elif mkdir ${quoted(path)}; then echo $MADE; else echo failed; fi"

        /**
         * The start of Kestrel's picker activity for the pick's [request] and [generation], which `folder-pick` answered, with
         * the generation as the intent's identity (`-i`), as PickerActivity.intent gives it to a start in Kestrel's process
         * (gate 8H-3): Android compares a start's intent with the root intents of the tasks without their extras, so
         * without its own identity a pick's start only brings the previous pick's task to the front, also while that
         * activity is finishing, and no picker opens.
         */
        fun pickerCommand(request: String, generation: String): String =
            "am start -W -n $PICKER --es request $request --es generation $generation -i $generation"

        /** [path] below the primary storage as one quoted word of the device's shell, as `ShellFolders.quoted` gives it. */
        private fun quoted(path: String): String {
            require('\'' !in path) { "A shell's folder path holds no quote" }
            return "'/sdcard/$path'"
        }
    }
}
