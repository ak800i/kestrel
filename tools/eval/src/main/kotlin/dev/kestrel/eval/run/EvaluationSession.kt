package dev.kestrel.eval.run

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.Hooks
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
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
 * scripted model's scripts go ([ScriptInstaller]). The hook deletes it once it read it.
 */
class DeviceFixturePush(private val device: Device) : FixturePush {
    override fun push(fixture: String, zip: Path) {
        device.push(zip, TEMPORARY)
        device.idempotent(
            "run-as dev.kestrel sh -c 'mkdir -p files/customization-fixtures && cat $TEMPORARY > files/customization-fixtures/$fixture.zip' && rm -f $TEMPORARY",
        )
    }

    private companion object {
        const val TEMPORARY = "/data/local/tmp/kestrel-fixture.zip"
    }
}

/**
 * A series' evaluation session (main spec 22.9.1 and 22.9.2; plan 8C): [hooks] give every tagged input and every memory
 * alias in it. [open] closes the sessions that an earlier series left, takes out the canaries that an interrupted series
 * left in the owner's memory (`clear-canaries`, by their shape, without their token), reads the owner's hashes, pushes
 * the fixture (`eval/customizations/<fixture>/`, packed as a zip) unless it is [NONE], sets the owner's canaries in his
 * memory (spec 18.8: a fact, an alias, a route note and a routine, each with a new token) and opens the session; the
 * canaries' removal, again by `clear-canaries`, and the session's close are restores, so that an error or Ctrl+C runs
 * them too. It checks that the owner's routine matches for him and not in the session. [end] reads the owner's scan,
 * removes the canaries, closes the session, and stops the series with a [Refusal] when a request held the token, when
 * the scan could not keep its counts, when a series with [rounds][end] scanned no request, or when the owner's hashes
 * changed meanwhile, which no run may cause.
 */
class EvaluationSession private constructor(
    private val base: Hooks,
    private val restores: Restores,
    private val mark: Int,
    private val owner: String,
    val session: String,
    val fixture: String,
) {
    val hooks: Hooks = base.inSession(session)

    /** Ends the series' session; [rounds] is false only for a series that runs no round, such as the export's and the share's. */
    fun end(rounds: Boolean = true) {
        val scan = base.requestScan()
        restores.runDownTo(mark).firstOrNull()?.let { throw Refusal("The evaluation's session or the owner's canaries could not be ended: ${it.what}.") }
        if (scan["ownerHits"] != "0") throw Refusal("A request of the evaluation held the owner's canaries: a round read the owner's memory.")
        if (scan["ownerReliable"] != "yes") throw Refusal("Kestrel could not keep the owner's scan, so the series proves nothing; see Kestrel's log.")
        if (rounds && (scan["ownerRequests"]?.toIntOrNull() ?: 0) == 0) throw Refusal("The series' rounds sent no request that the owner's scan read, so it proves nothing.")
        val after = ownerHashes(base)
        if (after != owner) throw Refusal("The owner's customizations, memory or safety settings changed during the series; compare them by hand.")
    }

    override fun toString(): String = "EvaluationSession(fixture=$fixture)"

    companion object {
        const val NONE = "none"

        /** The request that the owner's canary routine matches: the task dark-mode's, as the hook's `OwnerCanaries.PHRASING`. */
        const val OWNER_ROUTINE = "turn on dark mode"

        /** A fixture's name: `none`, or a folder of `eval/customizations/`. */
        val NAME = Regex("none|[a-z0-9-]{1,40}")

        fun open(
            hooks: Hooks,
            restores: Restores,
            console: Console,
            push: FixturePush,
            root: Path,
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
            if (fixture != NONE) push.push(fixture, pack(root, fixture))
            val mark = restores.mark()
            val token = "kestrelowner" + UUID.randomUUID().toString().replace("-", "").take(16)
            restores.push("the owner's canaries", "Run scripts\\hook.ps1 customization-eval -Do clear-canaries, which takes out every canary by its shape.") {
                if (hooks.clearOwnerCanaries()["left"] != "0") throw Refusal("The owner's canaries are still in his memory.")
            }
            if (hooks.ownerCanaries(token)["present"] != "4") throw Refusal("The owner's canaries are not all in his memory.")
            val session = hooks.customizationOpen(fixture, mode, agentFree)["session"] ?: throw Refusal("customization-eval opened no session.")
            restores.push("the evaluation's session", "None: Kestrel closes a session that a close left at its next start.") {
                hooks.customizationClose(session)
            }
            if (hooks.routineMatch(OWNER_ROUTINE)["match"] != "yes" || hooks.routineMatch(OWNER_ROUTINE, session)["match"] != "no") {
                restores.runDownTo(mark)
                throw Refusal("The owner's canary routine does not match only in his memory.")
            }
            return EvaluationSession(hooks, restores, mark, owner, session, fixture)
        }

        private fun ownerHashes(hooks: Hooks): String = hooks.ownerCheck().let { "${it["store"]} ${it["memory"]} ${it["settings"]}" }

        // The fixture's folder as a zip in the build folder, each file by its path below the folder, in the order of the paths.
        private fun pack(root: Path, fixture: String): Path {
            val folder = root.resolve("eval").resolve("customizations").resolve(fixture)
            if (!Files.isDirectory(folder)) throw Refusal("There is no fixture $fixture in eval/customizations.")
            val zip = Files.createDirectories(root.resolve("build").resolve("eval")).resolve("fixture-$fixture.zip")
            val files = Files.walk(folder).use { paths -> paths.filter { it.isRegularFile() }.toList() }.sortedBy { it.relativeTo(folder).toString() }
            ZipOutputStream(Files.newOutputStream(zip)).use { out ->
                for (file in files) {
                    out.putNextEntry(ZipEntry(file.relativeTo(folder).joinToString("/")))
                    Files.copy(file, out)
                    out.closeEntry()
                }
            }
            return zip
        }
    }
}
