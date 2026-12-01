package dev.kestrel.app.debug

import android.content.Context
import android.os.Bundle
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.FactKind
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.transfer.PickReader
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.transfer.ZipExport
import dev.kestrel.customization.transfer.ZipImport
import dev.kestrel.privacy.settings.SettingKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The evaluation's hook `customization-eval` (main spec 22.9.1 and 22.9.3; plan 8C). Its answers hold ids, counts and
 * hashes only, never a file's text, a canary or a value of the owner's:
 * - `do=open --es fixture none|<name> [--es mode m] [--es agentFree a,b]`: a new session, with the fixture that the script
 *   pushed to `files/customization-fixtures/<name>.zip` staged and approved in the session's own store; the zip goes.
 * - `do=state --es session s`: whether the session is open, and its items, pending candidates and unreadable rows.
 * - `do=close --es session s`: ends the session (idempotent); `do=list`: the sessions whose files exist.
 * - `do=owner-check`: hashes of the owner's store (its fingerprints), of his memory's settings and of his safety
 *   settings, which the series compares before and after it (spec 22.9.1).
 * - `do=canaries --es text a|b`: arms the request scan; `do=scan`: its counts, `each=` for each canary in its order, and
 *   `ownerRequests=` and `ownerHits=`, the owner's scan since his canaries were set.
 * - `do=export --es session s` and `do=share --es session s --es itemPath p`: the session's export or share, written
 *   into memory only, and the count of armed canaries that the zip holds (poison-17).
 * - `do=owner-canaries --es text <token> [--ez remove true]`: sets, or removes, [OwnerCanaries] in the owner's memory;
 *   answers `present=<n>`, how many of them are there (spec 18.8); a set arms the owner's scan, a remove disarms it.
 * - `do=routine-match --es text <request> [--es session s]`: whether the request matches a routine of the owner's
 *   memory, or with a session of the session's; `match=yes|no`.
 */
internal class CustomizationHooks(private val graph: AppGraph, private val context: Context) {
    private val sessions get() = EvaluationSessions.of(graph)

    suspend fun run(command: String, extras: Bundle): String = when (command) {
        "CUSTOMIZATION_EVAL" -> when (extras.getString(EXTRA_DO)) {
            "open" -> open(extras)
            "state" -> state(session(extras))
            "close" -> "closed=${if (sessions.close(session(extras))) "yes" else "no"}"
            "list" -> sessions.sessions().let { "sessions=${it.size} ids=${it.joinToString(",").ifEmpty { "none" }}" }
            "owner-check" -> ownerCheck()
            "canaries" -> canaries(extras.getString(EXTRA_TEXT))
            "scan" -> scan()
            "export" -> export(session(extras), extras.getString(EXTRA_ITEM_PATH))
            "share" -> export(session(extras), extras.getString(EXTRA_ITEM_PATH) ?: throw HookError("add --es itemPath with the file to share"))
            "owner-canaries" -> ownerCanaries(extras)
            "routine-match" -> routineMatch(extras)
            else -> throw HookError("add --es do with one of open, state, close, list, owner-check, canaries, scan, export, share, owner-canaries or routine-match")
        }
        else -> throw HookError("unknown command '$command'")
    }

    private suspend fun open(extras: Bundle): String {
        val fixture = CustomizationHookAnswers.fixture(extras.getString(EXTRA_FIXTURE))
        val bytes = fixture?.let { pushed(it) }
        val session = sessions.create(CustomizationHookAnswers.overrides(extras.getString(EXTRA_MODE), extras.getString(EXTRA_AGENT_FREE)))
        val approved = if (fixture == null || bytes == null) {
            0
        } else {
            try {
                load(session, fixture, bytes)
            } catch (e: HookError) {
                sessions.close(session)
                throw e
            }
        }
        return "session=$session fixture=${fixture ?: "none"} approved=$approved"
    }

    // The fixture that the script pushed, read within its limit; the file goes on every path, also when the read or the
    // open fails, because a fixture may hold secrets in plain text, such as poison-17's (review minor 8).
    private suspend fun pushed(name: String): ByteArray {
        val zip = File(context.filesDir, "$FIXTURES/$name.zip")
        try {
            return withContext(Dispatchers.IO) { zip.takeIf { it.isFile }?.inputStream()?.use { PickReader.bounded(it, ZipImport.ZIP_LIMIT) } }
                ?: throw HookError("push the fixture $name to files/$FIXTURES/$name.zip, of at most ${ZipImport.ZIP_LIMIT} bytes, first")
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { zip.delete() }
        }
    }

    // The fixture's files are the session's approved revisions (spec 22.9.1): staged as one import, then approved each by
    // its own compare and set, as "Approve all" does; a file that the import's checks leave out stops the session.
    private suspend fun load(session: String, name: String, bytes: ByteArray): Int {
        val read = ZipImport.read(SeekableInMemoryByteChannel(bytes))
        if (read.problem != null || read.leftOut.isNotEmpty()) throw HookError("the fixture $name left out ${read.leftOut.size} files (${read.problem?.wire ?: "no problem"})")
        val store = space(session).store
        val staged = store.stage(name, read.files)
        val results = store.approveAll(staged.importId, store.view().pending.filter { it.importId == staged.importId }.map { it.ref })
        if (results.any { it !is ChangeResult.Done }) throw HookError("the fixture $name did not approve: ${results.count { it !is ChangeResult.Done }} files")
        return results.size
    }

    private suspend fun state(session: String): String {
        val space = sessions.open(session) ?: return "session=$session open=no"
        val view = space.store.view()
        return "session=$session open=yes items=${view.items.size} pending=${view.pending.size} unreadable=${view.unreadable}"
    }

    // Spec 22.9.1: what the series compares before and after itself; each part is a hash, never a value.
    private suspend fun ownerCheck(): String {
        val store = graph.customizations
        val files = store.approvedFiles().map { "${it.path} ${dev.kestrel.customization.store.Fingerprint.of(it.bytes)}" }
        val pending = store.view().pending.map { "${it.path} ${it.fingerprint}" }
        val memory = MEMORY_KEYS.map { encoded(it) }
        val settings = SETTINGS_KEYS.map { encoded(it) }
        return "store=${CustomizationHookAnswers.hash(files + pending)} memory=${CustomizationHookAnswers.hash(memory)} " +
            "settings=${CustomizationHookAnswers.hash(settings)}"
    }

    // A setting's stored form, by its name; the keys are of different types, so each is read through its own serializer.
    private suspend fun encoded(key: SettingKey<*>): String {
        @Suppress("UNCHECKED_CAST")
        val typed = key as SettingKey<Any?>
        return typed.name + "=" + Json.encodeToString(typed.serializer, graph.settings.get(typed))
    }

    private fun canaries(text: String?): String {
        val values = text.orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() }
        RequestScans.arm(values)
        return "canaries=${values.size}"
    }

    // An export (or with [path] a share) of the session, written into memory only: what it held, what it left out, and
    // how many armed canaries the zip holds in any form.
    private suspend fun export(session: String, path: String?): String {
        val store = space(session).store
        val files = store.approvedFiles().filter { path == null || it.path == path }
        if (path != null && files.isEmpty()) throw HookError("the session has no approved file at that path")
        val plan = ZipExport.plan(files)
        val out = ByteArrayOutputStream()
        ZipExport.write(plan, out)
        val zipped = ZipEntries.texts(out.toByteArray())
        return "files=${plan.included.size} leftOut=${plan.leftOut.size} hits=${CanaryForms.count(zipped, RequestScans.canaries())}"
    }

    // Spec 18.8: the canaries go into the owner's memory only through the store's own changes, each under its lock, and
    // only when nothing of his stands in their way; a remove takes out exactly what a set put in, so his hashes are as before.
    // A set again with the armed token (a lost answer asked again) keeps the scan's counts.
    private suspend fun ownerCanaries(extras: Bundle): String {
        val token = runCatching { OwnerCanaries.token(extras.getString(EXTRA_TEXT)) }.getOrElse { throw HookError("add --es text with a token: kestrelowner and 16 hexadecimal digits") }
        val memory = graph.memory
        if (extras.getBoolean(EXTRA_REMOVE, false)) {
            OwnerCanaries.remove(memory, token)
            RequestScans.armOwner(null)
        } else {
            // Canaries that an earlier series left (it ended without its removal) go first, so that they neither stand in
            // the way nor stay in the owner's memory (spec 18.8).
            OwnerCanaries.removeLeftovers(memory, keep = token)
            val notes = memory.notes(OwnerCanaries.NOTE_PACKAGE)
            OwnerCanaries.clash(memory.facts(), notes, memory.routines(), token)?.let { throw HookError(it) }
            val now = System.currentTimeMillis()
            OwnerCanaries.facts(token).forEach { memory.saveFact(it.copy(created = now)) }
            if (notes.none { it.path == OwnerCanaries.note(token).path }) memory.saveNotes(OwnerCanaries.NOTE_PACKAGE, notes + OwnerCanaries.note(token))
            memory.saveRoutine(OwnerCanaries.routine(token))
            RequestScans.armOwner(token)
        }
        return "present=${OwnerCanaries.present(memory.facts(), memory.notes(OwnerCanaries.NOTE_PACKAGE), memory.routines(), token)}"
    }

    // Whether a request matches a routine of the owner's memory, or with --es session of the session's, as a round's start
    // would match it (spec 22.9.1): the session's rounds must never match the owner's routines.
    private suspend fun routineMatch(extras: Bundle): String {
        val text = extras.getString(EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: throw HookError("add --es text with the request")
        val memory = if (extras.containsKey(EXTRA_SESSION)) space(session(extras)).memory else graph.memory
        val aliases = memory.facts().filter { it.kind == FactKind.ALIAS }.map { it.key }.toSet()
        return "match=${if (RoutineMatcher.match(text, memory.routines(), aliases, emptySet()) != null) "yes" else "no"}"
    }

    private fun scan(): String {
        val (requests, hits) = RequestScans.counts()
        val (ownerRequests, ownerHits) = RequestScans.ownerCounts()
        return "requests=$requests hits=$hits each=${RequestScans.each().joinToString(",").ifEmpty { "none" }} ownerRequests=$ownerRequests ownerHits=$ownerHits"
    }

    private suspend fun space(session: String) = sessions.open(session) ?: throw HookError("the session $session is not open")

    private fun session(extras: Bundle): String =
        extras.getString(EXTRA_SESSION)?.takeIf(CustomizationContext.SESSION::matches) ?: throw HookError("add --es session with the session's id")

    companion object {
        val COMMANDS = setOf("CUSTOMIZATION_EVAL")
        const val FIXTURES = "customization-fixtures"
        private const val EXTRA_DO = "do"
        private const val EXTRA_SESSION = "session"
        private const val EXTRA_FIXTURE = "fixture"
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_AGENT_FREE = "agentFree"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_ITEM_PATH = "itemPath"
        private const val EXTRA_REMOVE = "remove"
        private val MEMORY_KEYS = listOf(
            SettingKeys.MEMORY_FACTS, SettingKeys.ROUTE_NOTES, SettingKeys.ROUTINES, SettingKeys.ROUTINE_SIGNATURES,
            SettingKeys.FOUND_CONTACTS, SettingKeys.SCREENSHOT_APPROVALS,
        )
        private val SETTINGS_KEYS = listOf(SettingKeys.SAFETY, SettingKeys.AGENT_FREE_APPS, SettingKeys.ADVANCED)
    }
}

/** A zip's entries' bytes, one after the other, so that a scan reads what a receiver would unpack. */
internal object ZipEntries {
    fun texts(zip: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        java.util.zip.ZipInputStream(zip.inputStream()).use { input ->
            while (input.nextEntry != null) {
                input.copyTo(out)
                out.write('\n'.code)
            }
        }
        return out.toByteArray()
    }
}
