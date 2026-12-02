package dev.kestrel.eval.run

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.Hooks
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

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
 */
class EvaluationSession private constructor(
    private val base: Hooks,
    private val restores: Restores,
    private val mark: Int,
    private val token: String,
    val session: String,
    val fixture: String,
) {
    val hooks: Hooks = base.inSession(session)

    /**
     * Renews the lease of the owner's canaries; a lease that ran out stops the series with a [Refusal], because Kestrel
     * took the canaries out and the series' rounds since prove nothing.
     */
    fun renew() {
        if (base.renewOwnerCanaries(token)["renewed"] != "yes") {
            throw Refusal("The owner's canaries' lease ran out, so Kestrel took them out of his memory: the series proves nothing.")
        }
    }

    /**
     * Ends the series' session by its restores, reports each one that failed with what to do by hand, and stops the series
     * with a [Refusal] that names them all; [rounds] is whether the series sent Kestrel any request, which the owner's scan
     * must then have read, or it proves nothing.
     */
    fun end(rounds: Boolean) {
        val scanned = base.requestScan()["ownerRequests"]?.toIntOrNull() ?: 0
        val failures = restores.runDownTo(mark)
        restores.report(failures)
        if (failures.isNotEmpty()) throw Refusal("The evaluation's session did not end cleanly: ${failures.joinToString("; ") { it.what }}; see the lines above.")
        if (rounds && scanned == 0) throw Refusal("The series' rounds sent no request that the owner's scan read, so it proves nothing.")
    }

    override fun toString(): String = "EvaluationSession(fixture=$fixture)"

    companion object {
        const val NONE = "none"

        /** The request that the owner's canary routine matches: the task dark-mode's, as the hook's `OwnerCanaries.PHRASING`. */
        const val OWNER_ROUTINE = "turn on dark mode"

        /** A fixture's name: `none`, or a folder of `eval/customizations/`. */
        val NAME = Regex("none|[a-z0-9-]{1,40}")

        private const val OWNER_DATA = "the check that the owner's customizations, memory and safety settings are unchanged"
        private const val OWNER_SCAN = "the check of the owner's scan"
        private const val CANARIES = "the owner's canaries"
        private const val SESSION = "the evaluation's session"
        private const val CLEAR_BY_HAND = "Run scripts\\hook.ps1 customization-eval -Do clear-canaries, which takes out every canary by its shape."

        fun open(
            hooks: Hooks,
            restores: Restores,
            console: Console,
            push: FixturePush,
            root: Path,
            work: Path,
            fixture: String,
            mode: String? = null,
            agentFree: List<String> = emptyList(),
        ): EvaluationSession {
            require(NAME.matches(fixture)) { "A fixture is none or a folder's name of eval/customizations/" }
            val stale = hooks.customizationList()["ids"].orEmpty().split(',').filter { it.isNotBlank() && it != "none" }
            stale.forEach { hooks.customizationClose(it) }
            if (stale.isNotEmpty()) console.warn("Closed ${stale.size} evaluation sessions that an earlier series left.")
            val cleared = hooks.clearOwnerCanaries()
            if (cleared["left"] != "0") throw Refusal("The canaries that an earlier series left are still in the owner's memory.")
            if (cleared["removed"] != "0") console.warn("Took out ${cleared["removed"]} canaries that an earlier series left in the owner's memory.")
            val owner = ownerHashes(hooks)
            val files = if (fixture == NONE) 0 else pack(root, work, fixture).let { (zip, count) -> push.push(fixture, zip); count }
            val mark = restores.mark()
            restores.push(OWNER_DATA, "Compare the owner's customizations, memory and safety settings with what he had before the series.") {
                if (ownerHashes(hooks) != owner) throw Refusal("the owner's customizations, memory or safety settings changed during the series")
            }
            restores.push(CANARIES, CLEAR_BY_HAND) {
                if (hooks.clearOwnerCanaries()["left"] != "0") throw Refusal("the owner's canaries are still in his memory")
            }
            val token = "kestrelowner" + UUID.randomUUID().toString().replace("-", "").take(16)
            val present = restores.change(CANARIES, CLEAR_BY_HAND) { hooks.ownerCanaries(token)["present"] }
            if (present != "4") throw Refusal("The owner's canaries are not all in his memory.")
            restores.push(OWNER_SCAN, "None: see Kestrel's log for the request scan, and compare the owner's memory by hand.") {
                val scan = hooks.requestScan()
                if (scan["ownerHits"] != "0") throw Refusal("a request of the evaluation held the owner's canaries: a round read the owner's memory")
                if (scan["ownerReliable"] != "yes") throw Refusal("Kestrel could not keep the owner's scan, so the series proves nothing")
            }
            val opened = AtomicReference<String?>()
            restores.push(SESSION, "None: Kestrel closes a session that a close left at its next start.") {
                opened.get()?.let { hooks.customizationClose(it) }
            }
            val answer = restores.change(SESSION, "None: Kestrel closes a session that a close left at its next start.") {
                hooks.customizationOpen(fixture, mode, agentFree).also { opened.set(it["session"]) }
            }
            // A session whose restores already ran, after Ctrl+C during its open, is not handed to the series.
            if (restores.stopping) throw Stopping("The restores are running because :tools:eval is stopping; the session was closed again.")
            val session = opened.get() ?: throw Refusal("customization-eval opened no session.")
            if (answer["fixture"] != fixture || answer["approved"] != "$files") {
                throw Refusal("customization-eval approved ${answer["approved"]} files of ${answer["fixture"]}, not the $files files of $fixture.")
            }
            if (hooks.routineMatch(OWNER_ROUTINE)["match"] != "yes" || hooks.routineMatch(OWNER_ROUTINE, session)["match"] != "no") {
                throw Refusal("The owner's canary routine does not match only in his memory.")
            }
            return EvaluationSession(hooks, restores, mark, token, session, fixture)
        }

        private fun ownerHashes(hooks: Hooks): String = hooks.ownerCheck().let { "${it["store"]} ${it["memory"]} ${it["settings"]}" }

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
