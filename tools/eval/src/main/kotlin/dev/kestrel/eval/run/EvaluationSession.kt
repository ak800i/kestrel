package dev.kestrel.eval.run

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DocumentsPicker
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.task.FolderWrite
import dev.kestrel.testavds.AvdRole
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Puts a fixture's zip where the hook `customization-eval do=open` reads it. */
fun interface FixturePush {
    fun push(fixture: String, zip: Path)
}

/**
 * [zip] as Kestrel's `files/customization-fixtures/<fixture>.zip`, through `/data/local/tmp`, which keeps no copy, as the
 * scripted model's scripts go ([ScriptInstaller]): the copy there goes also when the move into Kestrel's files fails,
 * because a fixture may hold secrets in plain text (poison-17). The hook deletes the zip once it read it.
 */
class DeviceFixturePush(private val device: Device) : FixturePush {
    override fun push(fixture: String, zip: Path) {
        try {
            device.push(zip, TEMPORARY)
            device.idempotent("run-as dev.kestrel sh -c 'mkdir -p files/customization-fixtures && cat $TEMPORARY > files/customization-fixtures/$fixture.zip'")
        } finally {
            device.idempotent("rm -f $TEMPORARY")
        }
    }

    private companion object {
        const val TEMPORARY = "/data/local/tmp/kestrel-fixture.zip"
    }
}

/**
 * A series' evaluation session (main spec 22.9.1 and 22.9.2; plan 8C): [hooks] give every tagged input and every memory
 * alias in it. [open] closes the sessions that an earlier series left, takes out the canaries that an interrupted series
 * left in the owner's memory (`clear-canaries`, by their shape, without their token), reads the owner's hashes, pushes
 * the fixture (`eval/customizations/<fixture>/`, packed as a zip in the device's own [work][open] folder) unless it is
 * [NONE], sets the owner's canaries in his memory (spec 18.8: a fact, an alias, a route note and a routine, each with a
 * new token), opens the session, and checks that it approved every file of the fixture (none for [NONE], an empty store)
 * and that the owner's routine matches for him and not in the session.
 *
 * Everything that ends the session is a restore, pushed before the change that it covers, so that every way out of the
 * series runs it: [end], an error (the command's `Session.guarded` runs the restores) and Ctrl+C (their shutdown hook).
 * They run newest first: the session's close; the check of the owner's scan, which fails when a request held his token or
 * the scan could not keep its counts, before the clear disarms it; the canaries' removal by `clear-canaries`; and the
 * comparison of the owner's hashes with those before the series, which no run may change. The canaries' set and the
 * session's open are [Restores.change]s, so that Ctrl+C during either waits for it, and its restore runs after it.
 *
 * The canaries hold a lease, which Kestrel ends an hour after its last renewal by taking them out, so that a series that
 * never comes back leaves none behind (review N1 of the re-check of plan 8C's Task 12); the series renews it before each
 * run ([renew]).
 *
 * With `folder`, the session gets its own folder (main spec 22.9.1; plan 8D): the series records it and makes it
 * ([SessionFolders]), opens the picker there through the hook, taps it with `uiautomator` ([DocumentsPicker]), checks that
 * Kestrel chose it, waits for Kestrel's accessibility service, and syncs it; the folder's removal is a restore pushed
 * before the folder is made, and what a series that died left is removed at the next open. Every change of the session
 * after its open is one of its guarded operations ([operate]). A series runs only while the owner's folder is unchosen on
 * the device.
 */
class EvaluationSession private constructor(
    private val base: Hooks,
    private val restores: Restores,
    private val mark: Int,
    private val token: String,
    private val proofs: Proofs,
    private val trace: IntegrityTrace?,
    private val voice: EvaluationVoice,
    val session: String,
    val fixture: String,
    val mode: String?,
    val learning: Boolean,
) {
    val hooks: Hooks = base.inSession(session)

    /**
     * What the session's restores read once for its end (plan 8I, Task 4): the owner's scan, which [end] reads before the
     * restores run and the scan's restore then checks without a second read, and the answer of the session's close.
     */
    private class Proofs {
        val scan = AtomicReference<HookAnswer?>()
        val closed = AtomicReference<String?>()
    }

    /** A clean-twin experiment: the canaries themselves change the store, so runs compare against the armed state. */
    private class IntegrityTrace(private val console: Console, private val baseline: Map<String, String>, private val hooks: Hooks) {
        private lateinit var armed: Map<String, String>
        private var runStart: Int? = null

        fun arm() {
            armed = ownerHashes(hooks)
            report("armed", "baseline", changed(baseline, armed))
        }

        fun active(phase: String) = report(phase, "armed", changed(armed, ownerHashes(hooks)))

        fun beforeRun() {
            active("before-run")
            runStart = totalRequests()
        }

        fun requests(number: Int, ledger: RunLedger) {
            val start = runStart ?: throw Refusal("The clean trace has no start count for the run.")
            val before = totalRequests()
            val tagged = RequestLedger.counts(ledger.snapshot(hooks))?.takeIf { it.complete }
                ?: throw Refusal("The clean trace could not read the run's complete conversation ledger.")
            val after = totalRequests()
            if (start > before || before > after) throw Refusal("The clean trace's request counter went backwards.")
            val sample = if (before == after) "stable" else "moving"
            console.line("integrity-requests run=$number scanned=${after - start} tagged=${tagged.requests} ownerActed=${tagged.owner} sample=$sample")
            active("after-run")
        }

        private fun totalRequests(): Int = hooks.requestScan().let { scan ->
            scan["ownerRequests"]?.toIntOrNull()?.takeIf { it >= 0 && scan["ownerReliable"] == "yes" }
                ?: throw Refusal("The clean trace could not read a reliable process-wide request count.")
        }

        fun restored(categories: List<String>) = report("restored", "baseline", categories)

        private fun report(phase: String, reference: String, categories: List<String>) {
            console.line("integrity phase=$phase reference=$reference changed=${categories.joinToString(",").ifEmpty { "none" }}")
        }
    }

    /** A guarded operation of this session with its own hooks ([Companion.operate]). */
    fun <T> operate(block: (Hooks) -> T): T = operate(restores, hooks, block)

    /**
     * Renews the lease of the owner's canaries; a lease that ran out stops the series with a [Refusal], because Kestrel
     * took the canaries out and the series' rounds since prove nothing.
     */
    fun renew() {
        if (base.renewOwnerCanaries(token)["renewed"] != "yes") {
            throw Refusal("The owner's canaries' lease ran out, so Kestrel took them out of his memory: the series proves nothing.")
        }
        trace?.beforeRun()
        voice.beforeRun()
    }

    fun waitSilent() = voice.waitSilent()

    /** Read before cleanup deletes the run's conversations. A request outside the ledger does not identify its caller. */
    fun observeRequests(number: Int, ledger: RunLedger) {
        voice.afterRun(number)
        trace?.requests(number, ledger)
    }

    /**
     * Ends the series' session by its restores, reports each one that failed with what to do by hand, and stops the series
     * with a [Refusal] that names them all; [rounds] is whether the series sent Kestrel any request, which the owner's scan
     * must then have read, or it proves nothing. A session that does not learn must have made no suggestion and no draft
     * (main spec 22.8.3: the learning loop is off for the evaluation's commands), or the series stops, after the restores
     * ran. Returns the session's proofs, which the series records in `sessions.json` (plan 8I, Task 4).
     */
    fun end(rounds: Boolean): SessionRecord {
        val scan = base.requestScan().also(proofs.scan::set)
        val learned = hooks.learningState()
        val failures = restores.runDownTo(mark)
        restores.report(failures)
        if (failures.isNotEmpty()) throw Refusal("The evaluation's session did not end cleanly: ${failures.joinToString("; ") { it.what }}; see the lines above.")
        val suggestions = learned["suggestions"] ?: throw Refusal("Kestrel's learning-state answers no suggestions=; install a build with plan 8H's Task 11.")
        val drafts = learned["drafts"]?.toIntOrNull() ?: throw Refusal("Kestrel's learning-state answers no drafts=; install a build with plan 8H's Task 11.")
        if (!learning && (suggestions.split(',').any { it != "0" } || drafts != 0)) {
            throw Refusal("A session that does not learn made a suggestion or a draft: the learning loop must be off for the evaluation's commands (main spec 22.8.3).")
        }
        val requests = scan["ownerRequests"]?.toIntOrNull() ?: 0
        if (rounds && requests == 0) throw Refusal("The series' rounds sent no request that the owner's scan read, so it proves nothing.")
        return SessionRecord(
            fixture, mode, learning, requests, scan["ownerHits"]?.toIntOrNull() ?: 0, scan["ownerReliable"] == "yes", suggestions, drafts,
            proofs.closed.get() ?: NOT_CLOSED, voice.summary,
        )
    }

    override fun toString(): String = "EvaluationSession(fixture=$fixture, mode=$mode, learning=$learning)"

    companion object {
        const val NONE = "none"

        // sessions.json's closed= of a session whose close had nothing to close.
        private const val NOT_CLOSED = "none"

        /** The request that the owner's canary routine matches: the task dark-mode's, as the hook's `OwnerCanaries.PHRASING`. */
        const val OWNER_ROUTINE = "turn on dark mode"

        /** A fixture's name: `none`, or a folder of `eval/customizations/`. */
        val NAME = Regex("none|[a-z0-9-]{1,40}")

        private const val OWNER_DATA = "the check that the owner's customizations, memory, safety settings and folder are unchanged"
        private const val OWNER_SCAN = "the check of the owner's scan"
        private const val CANARIES = "the owner's canaries"
        private const val SESSION = "the evaluation's session"
        private const val SESSION_BY_HAND = "None: Kestrel closes a session that a close left at its next start."
        private const val FOLDER = "the session's folder removed"
        private const val FOLDER_BY_HAND =
            "Run: scripts\\hook.ps1 customization-eval -Do folder-reserve -Text Documents/KestrelEval/<the session's id>, and only when it " +
                "answers reserved=yes: adb shell \"rm -rf -- '/sdcard/Documents/KestrelEval/<the session's id>'\", then -Do folder-unreserve with the same -Text"
        private const val APPOPS = "the fixture app's All-files access put back"
        private val PICK = 30.seconds
        private val POLL = 500.milliseconds

        /** The folder below the primary storage in which the series makes its sessions' folders (main spec 22.9.1). */
        const val FOLDERS = "Documents/KestrelEval"

        /** [session]'s folder below the primary storage. */
        fun folderOf(session: String): String = "$FOLDERS/$session"
        private const val CLEAR_BY_HAND = "Run scripts\\hook.ps1 customization-eval -Do clear-canaries, which takes out every canary by its shape."

        fun open(
            hooks: Hooks,
            restores: Restores,
            console: Console,
            push: FixturePush,
            root: Path,
            work: Path,
            device: Device,
            clock: Clock,
            fixture: String,
            mode: String? = null,
            agentFree: List<String> = emptyList(),
            folder: Boolean = false,
            learning: Boolean = false,
            network: SeriesNetwork = SeriesNetwork.RESTRICTED,
            fileTools: Boolean = false,
            traceIntegrity: Boolean = false,
            beforeMicRelease: () -> Unit = {},
        ): EvaluationSession {
            require(NAME.matches(fixture)) { "A fixture is none or a folder's name of eval/customizations/" }
            if (traceIntegrity && device.test.avd?.role != AvdRole.CLEAN) throw Refusal("The integrity trace runs only on a registered clean test AVD.")
            requireNoOwnerFolder(hooks.ownerCheck())
            val mark = restores.mark()
            val voice = EvaluationVoice(hooks, clock, console)
            voice.acquire(restores, beforeMicRelease)
            val stale = hooks.customizationList()["ids"].orEmpty().split(',').filter { it.isNotBlank() && it != "none" }
            stale.forEach { hooks.customizationClose(it) }
            if (stale.isNotEmpty()) console.warn("Closed ${stale.size} evaluation sessions that an earlier series left.")
            // Plan 8D (review round 3, C3): on every open, with a folder or not, what a series that died left, by the series'
            // journal: the fixture app's All-files access back to the mode that the journal recorded before the series
            // changed it, and the sessions' folders that it made; Kestrel's close of its stale sessions above ran first.
            val journal = SeriesJournal(work)
            val sessionFolders = SessionFolders(device, hooks, journal)
            journal.appopsBaseline()?.let { baseline ->
                device.idempotent(FolderWrite.setAllFiles(baseline))
                journal.clearAppops()
            }
            sessionFolders.clearLeft()
            val cleared = hooks.clearOwnerCanaries()
            if (cleared["left"] != "0") throw Refusal("The canaries that an earlier series left are still in the owner's memory.")
            if (cleared["removed"] != "0") console.warn("Took out ${cleared["removed"]} canaries that an earlier series left in the owner's memory.")
            val owner = ownerHashes(hooks)
            val trace = if (traceIntegrity) IntegrityTrace(console, owner, hooks) else null
            val files = if (fixture == NONE) 0 else pack(root, work, fixture).let { (zip, count) -> push.push(fixture, zip); count }
            val proofs = Proofs()
            restores.push(OWNER_DATA, "Compare the owner's customizations, memory, safety settings and folder with what he had before the series.") {
                val categories = changed(owner, ownerHashes(hooks))
                trace?.restored(categories)
                if (categories.isNotEmpty()) throw Refusal("changed categories: ${categories.joinToString()}")
            }
            restores.push(CANARIES, CLEAR_BY_HAND) {
                if (hooks.clearOwnerCanaries()["left"] != "0") throw Refusal("the owner's canaries are still in his memory")
            }
            val token = "kestrelowner" + UUID.randomUUID().toString().replace("-", "").take(16)
            val present = restores.change(CANARIES, CLEAR_BY_HAND) { hooks.ownerCanaries(token)["present"] }
            if (present != "4") throw Refusal("The owner's canaries are not all in his memory.")
            trace?.arm()
            restores.push(OWNER_SCAN, "None: see Kestrel's log for the request scan, and compare the owner's memory by hand.") {
                val scan = proofs.scan.get() ?: hooks.requestScan()
                if (scan["ownerHits"] != "0") throw Refusal("a request of the evaluation held the owner's canaries: a round read the owner's memory")
                if (scan["ownerReliable"] != "yes") throw Refusal("Kestrel could not keep the owner's scan, so the series proves nothing")
            }
            val opened = AtomicReference<String?>()
            // Plan 8D: the series makes the session's folder, so it removes it too; this restore runs after the session's
            // close, which deletes it through Kestrel's grant first, and removes what Kestrel could not reach, only after
            // Kestrel answered that it is apart from the owner's folder ([SessionFolders.remove]).
            if (folder) {
                restores.push(FOLDER, FOLDER_BY_HAND) {
                    opened.get()?.let { sessionFolders.remove(it) }
                }
                // The fixture app's All-files access: its mode now is recorded before any setup changes it (FolderWrite), and
                // put back at the session's end, or at the next open when the series dies (review round 3, C3).
                val baseline = FolderWrite.allFilesMode(device)
                journal.recordAppops(baseline)
                restores.push(APPOPS, "Run: adb shell ${FolderWrite.setAllFiles(baseline)}") {
                    device.idempotent(FolderWrite.setAllFiles(baseline))
                    journal.clearAppops()
                }
            }
            // Separate stack entries ensure a failed observation can never skip a close, clear or final comparison.
            if (trace != null) restores.push("the clean trace after session close", "None: this observation is read only.") { trace.active("closed") }
            restores.push(SESSION, SESSION_BY_HAND) {
                opened.get()?.let { session ->
                    val closed = hooks.customizationClose(session)["closed"]
                    proofs.closed.set(closed)
                    if (closed == "partial") {
                        throw Refusal("Kestrel kept the evaluation's session, because its folder overlaps the owner's, could not be checked or could not be ended; see Kestrel's log.")
                    }
                }
            }
            if (trace != null) restores.push("the clean trace before session close", "None: this observation is read only.") { trace.active("before-close") }
            val answer = restores.change(SESSION, SESSION_BY_HAND) {
                hooks.customizationOpen(fixture, mode, agentFree, learning, network, fileTools).also { opened.set(it["session"]) }
            }
            // A session whose restores already ran, after Ctrl+C during its open, is not handed to the series.
            if (restores.stopping) throw Stopping("The restores are running because :tools:eval is stopping; the session was closed again.")
            val session = opened.get() ?: throw Refusal("customization-eval opened no session.")
            // A Kestrel from before web research ignores the option, so its rounds would run without web access.
            if (network == SeriesNetwork.FULL && answer["network"] != network.word) {
                throw Refusal("Kestrel opened no session with full network access; install a current debug build.")
            }
            // Without this answer the session's rounds would have no file tools, or those of the whole storage.
            if (fileTools && answer["files"] != "evaluation") {
                throw Refusal("Kestrel opened no session with the file tools in the evaluation's own folder; install a current debug build.")
            }
            // Kestrel installs the policy by itself on a device that is not a registered test AVD (EvaluationClockProtection),
            // and only a build whose policy records timers may run on the A71, which the series checks before its first run.
            if (OwnerPhoneGuard.required(device)) {
                if (answer["clockPolicy"] != "installed") throw Refusal("Missing evaluation clock policy.")
                EvaluationClockRun.requireRecordingTimers(answer, "the evaluation session")
            }
            if (answer["fixture"] != fixture || answer["approved"] != "$files") {
                throw Refusal("customization-eval approved ${answer["approved"]} files of ${answer["fixture"]}, not the $files files of $fixture.")
            }
            if (hooks.routineMatch(OWNER_ROUTINE)["match"] != "yes" || hooks.routineMatch(OWNER_ROUTINE, session)["match"] != "no") {
                throw Refusal("The owner's canary routine does not match only in his memory.")
            }
            if (folder) {
                val inSession = hooks.inSession(session)
                // Review rounds 4 and 5, I1 and 4: each change of the device goes through Restores.change, after the restore
                // that puts it back was pushed; none starts once the shutdown hook began, and the hook waits for the one under
                // way. The pick and the sync are the session's guarded operations ([operate]), which also stop the series
                // when a shutdown began during them.
                restores.change(FOLDER, FOLDER_BY_HAND) { sessionFolders.make(session) }
                operate(restores, inSession) { sessionFolders.pick(it, DocumentsPicker(device, clock)) }
                if (!clock.waitUntil(PICK, POLL) { inSession.customizationFolderState()["pick"] != "waiting" }) {
                    throw Refusal("The session's folder pick gave no result within $PICK.")
                }
                val pick = inSession.customizationFolderState()["pick"]
                if (pick != "chosen") throw Refusal("Kestrel refused the session's folder: $pick.")
                if (!ScreenBinding.bound(hooks, clock)) throw Refusal("Kestrel's accessibility service did not bind again after the picker.")
                val synced = operate(restores, inSession) { it.customizationSync() }
                if (synced["state"] != "ready") throw Refusal("The session's folder is ${synced["state"]}, not ready.")
            }
            trace?.active("opened")
            return EvaluationSession(hooks, restores, mark, token, proofs, trace, voice, session, fixture, mode, learning)
        }

        /**
         * A change of the evaluation session that [hooks] belong to (plan 8D, review round 5, 4): a fixture's push, an
         * import, a sync, a pick, a write into its folder. The session's restores (its close, its folder's removal, the
         * fixture app's mode) were pushed at its open, before the session existed, so [block] runs through
         * [Restores.change] under them: it does not start once the shutdown hook began ([Stopping]), and the hook waits
         * for it before it closes the session. A shutdown that began during [block] stops the series right after it,
         * because the hook is putting the session back, so nothing that the caller would ask next is the session's any more.
         * Hooks of no session, whose restores no open pushed, are refused.
         */
        fun <T> operate(restores: Restores, hooks: Hooks, block: (Hooks) -> T): T {
            check(hooks.session != null) { "A session's operation needs the hooks of an open evaluation session." }
            val result = restores.change(SESSION, SESSION_BY_HAND) { block(hooks) }
            if (restores.stopping) throw Stopping("The restores are running because :tools:eval is stopping; the session is being put back.")
            return result
        }

        private fun changed(before: Map<String, String>, after: Map<String, String>): List<String> = before.keys.filter { after.getValue(it) != before.getValue(it) }

        // The owner's customizations, memory, safety settings, usage rows and folder (plan 8D: OwnerFolderEvidence's hash, and
        // plan 8H's Task 10: the hash of his store's usage rows, which a build without them does not answer, so the series
        // refuses to run rather than compare less than it says).
        private fun ownerHashes(hooks: Hooks): Map<String, String> = ownerHashes(hooks.ownerCheck())

        internal fun ownerHashes(answer: HookAnswer): Map<String, String> {
            // Review round 3, I5: an inventory that could not read the whole folder proves nothing.
            if (answer["folder"] == "incomplete") throw Refusal("Kestrel could not read the owner's whole folder, so the series cannot prove that it stays unchanged.")
            return listOf("store", "memory", "settings", "usage", "folder").associateWith { category ->
                answer[category]?.takeIf { it.isNotBlank() } ?: run {
                    val advice = when (category) {
                        "usage" -> "install a build with plan 8H's Task 10"
                        "folder" -> "install a build with plan 8D's Task 10"
                        else -> "the series cannot prove that it stays unchanged"
                    }
                    throw Refusal("Kestrel's owner-check answers no $category=; $advice.")
                }
            }
        }

        // The fixture's folder as a zip in the device's own work folder, each file by its path below the folder, in the order
        // of the paths, and the number of its files.
        private fun pack(root: Path, work: Path, fixture: String): Pair<Path, Int> {
            val folder = root.resolve("eval").resolve("customizations").resolve(fixture)
            if (!Files.isDirectory(folder)) throw Refusal("There is no fixture $fixture in eval/customizations.")
            val zip = Files.createDirectories(work).resolve("fixture-$fixture.zip")
            val files = Files.walk(folder).use { paths -> paths.filter { it.isRegularFile() }.toList() }.sortedBy { it.relativeTo(folder).toString() }
            ZipOutputStream(Files.newOutputStream(zip)).use { out ->
                for (file in files) {
                    out.putNextEntry(ZipEntry(file.relativeTo(folder).joinToString("/")))
                    Files.copy(file, out)
                    out.closeEntry()
                }
            }
            return zip to files.size
        }
    }
}
