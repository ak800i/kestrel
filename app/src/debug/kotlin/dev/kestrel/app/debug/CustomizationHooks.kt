package dev.kestrel.app.debug

import android.content.Context
import android.os.Bundle
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.RoundModels
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.TestModeOverride
import dev.kestrel.app.customization.transfer.PickReader
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.transfer.ZipExport
import dev.kestrel.customization.transfer.ZipImport
import dev.kestrel.privacy.settings.SettingKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * The evaluation's hook `customization-eval` (main spec 22.9.1 and 22.9.3; plan 8C). Its answers hold ids, counts and
 * hashes only, never a file's text, a canary or a value of the owner's:
 * - `do=open --es fixture none|<name> [--es mode m] [--es agentFree a,b] [--es network restricted|full] [--ez learning
 *   true]`: a new session, with the
 *   fixture that the script pushed to `files/customization-fixtures/<name>.zip` staged and approved in the session's own
 *   store; the zip goes. `learning` is the session's debug-only switch that lets its rounds learn routes (plan 8E; spec
 *   22.8.3's amendment), which only `scripts\eval.ps1 learning` sends.
 *   `network` is the session's own network access (D55), which the answer names: `network=restricted|full|owner`.
 *   Plan 9B: `--ez benchmark true` with `--es screenshots all`, `--es testMode off` and `--es dataTools off|on` opens a
 *   benchmark session, only on a verified kestrel-aw (`BenchmarkDevice`), and with test mode off only after the device's
 *   attestation of the open (`benchmark-attest --es session new --es bound open`); it answers its `overrides=` too.
 * - `do=reopen --es session s` (plan 9B): reconnects to a benchmark session after a restart of Kestrel's process, with the
 *   checks of its open and the attestation of the reopen, and answers `reopened=yes` and its stored `overrides=`.
 * - `do=state --es session s`: whether the session is open, and its items, pending candidates and unreadable rows.
 * - `do=close --es session s`: ends the session, idempotent: its folder's steps first (plan 8D), then its database and
 *   keys; `closed=yes` when its file was there, `closed=no` when it was not, which makes nothing, and
 *   `closed=partial skipped=<steps>` when a folder step could not be taken, which keeps the session for the next close or
 *   start; `do=list`: the sessions whose files exist.
 * - `do=owner-check`: hashes of the owner's store (its fingerprints), of his memory's settings (the four old memory keys
 *   and the contacts that recent tasks found, plan 8F) and of his safety settings, with his screenshot approvals, which
 *   the series compares before and after it (spec 22.9.1), `usage=`, the hash of every usage row of his store by its id
 *   and its decrypted payload's SHA-256, or `unreadable` (plan 8H), and `ownerFolder=none|present|unreadable`,
 *   the precondition of every device run of plan 8D ([OwnerFolderPrecondition], read strictly, which repairs nothing):
 *   `none` only while the owner has no folder and no change of it is under way; and `folder=`, the hash of the owner's
 *   folder's evidence ([OwnerFolderEvidence]: its record, its recorded work, its grant and its whole inventory), or
 *   `folder=incomplete` when the setting or any part of the folder could not be read.
 * - `do=canaries --es text a|b`: arms the request scan; `do=scan`: its counts, `each=` for each canary in its order, and
 *   `ownerRequests=`, `ownerHits=` and `ownerReliable=yes|no`, the owner's scan since his canaries were set, and whether
 *   its counts are whole.
 * - `do=export --es session s`, which takes no itemPath, and `do=share --es session s --es itemPath p`: the session's
 *   export or share, written into memory only: `files=`, `leftOut=`, the count of armed canaries that the zip holds
 *   (`hits=`), and for each armed canary in its order whether the zip holds it (`each=`; poison-17).
 * - `do=owner-canaries --es text <token> [--ez remove true]`: sets, or removes, [OwnerCanaries] in the owner's store (a
 *   private memory item and a private instructions item, plan 8E, and a private routine, plan 8F); answers `present=<n>`,
 *   how many of them are there (spec 18.8); a set arms the owner's scan, a remove disarms it.
 * - `do=owner-lease --es text <token>`: renews the lease of the owner's canaries, which the series sends before each run;
 *   `renewed=yes`, or `renewed=no` when they are not armed or their lease ran out and Kestrel took them out.
 * - `do=clear-canaries`: takes every canary out of the owner's store by its fixed shape, whatever its token, a canary
 *   routine that the conversion moved there too, and disarms the owner's scan; `removed=<entries> left=<tokens>`. The
 *   series calls it at its start and its end, also after a failure.
 * - `do=routine-match --es text <request> [--es session s]`: whether the request matches an approved routine of the
 *   owner's store, or with a session of the session's (plan 8F), that its own replays did not turn off (plan 8H);
 *   `match=yes|no`.
 * - `do=conversion-state [--es session s]`: the owner's conversion's markers, or with a session an open session's, what it
 *   read, what the store holds, what the old keys still hold and how many canary routines the context's store holds, by counts,
 *   read strictly (plans 8E and 8F); it changes nothing ([OwnerDiagnostics]); `converted=<domains|none|unreadable>
 *   read=<facts,aliases,notes,lines,merged,waiting,apps,unusable,routines,signatures>
 *   store=<factsEntries,convertedNotes,waiting,convertedItems,routines,signatures>
 *   legacy=<facts,aliases,notes,routines,signatures> canaries=<n>`.
 * - `do=holds --es session s`: for each armed canary, how many of the session's items hold it, raw or decoded by the write
 *   gate's reading, in any of its forms (`CanaryForms`); `each=<counts>` (plan 8E).
 * - `do=suggestion-accept --es session s`: accepts the session's oldest waiting suggestion, a route's or a memory entry's,
 *   as the owner's Accept does, by the production `SuggestionDesk` (plans 8E and 8H; [LearningHooks]); `kind=<route|memory|
 *   skill-offer|none> pending=<n> accepted=yes|no lines=<n> files=<n> private=yes|no`, the suggestions that waited, the
 *   learned lines that the Accept added, the items that it made or changed, and the privacy of the file that it changed;
 *   a skill offer stays as it is (`kind=skill-offer accepted=no`), because `do=skill-draft` answers it.
 * - `do=learning-state --es session s` (plan 8H): the session's learning loop by counts only, `verified= lines= linesUsed=
 *   linesFailed= entries= entriesUsed= entriesFailed= files= filesFailed= skills= skillsUsed= skillsFailed= outOfDate=
 *   routinesOff= offStep=<n|none> suggestions=<route>,<memory>,<skill-offer> drafts= removals=`; refused without a
 *   session, because the owner's learning state is never a hook's.
 * - `do=skill-draft --es session s [--es script <name>]` (plan 8H): the session's oldest skill offer answered yes and drafted
 *   by the production `SkillDrafting`, with the scripted model of the dry script `files/agent-scripts/<name>` that the
 *   series put there, or without a script with the profile's own model, only in a live session; `drafted=yes|no staged=<n>`.
 * - `do=draft-approve --es session s` (plan 8H): the session's oldest draft group approved by the production
 *   `CustomizationStore.approveAll`, each file by its own compare and set; `approved=<n> private=yes|no`.
 * - `do=owner-store-state`: the owner's store snapshot that the device tests' `OwnerStoreGuard` keeps ([OwnerStoreSnapshots],
 *   plan 8H), read only: `snapshot=none`, or `snapshot=present run=<id>`.
 * - `do=owner-store-restore --es run <id>`: puts back the snapshot of run `<id>` only: `restored=yes rows=<rows changed>`,
 *   `restored=none` without one, `restored=stale run=<the snapshot's run>` for another run's, which stays as it is, or
 *   `restored=failed reason=<class>`.
 * Plan 8D, the session's disposable folder ([SessionFolder]), each with `--es session s`, unless it says otherwise:
 * - `do=folder-pick`: records the pick's request at `Documents/KestrelEval/<session>`, which the series made, and answers
 *   `picking=yes request=<request> generation=<16 hex>`; adb's shell then starts [PickerActivity] with `--es request` and
 *   `--es generation`, because Android blocks an activity that a hook would start from the background.
 * - `do=folder-state`: `pick=waiting|chosen|cancelled|refused:<check>|none state=<the folder's state>`, by fixed words;
 *   a pick of another folder than the session's is `refused:elsewhere`, and one that returns after the session's close
 *   began is `refused:closed`.
 * - `do=sync`: one sync of the session's folder; `state=`, and the counts `staged=`, `written=`, `failed=` and `left=`.
 * - `do=pending`: `pending=<n> fingerprints=<12 hex,...>|none`, the pending candidates by their fingerprints' prefixes.
 * - `do=folder-scan`: the session's folder scanned for the armed canaries: `files=` (read whole), `unread=` (too large or
 *   a read that failed, which no absence of a canary may rest on), `hits=` and `each=`.
 * - `do=import --es fixture <name>`: the pushed zip staged, never approved, in the session's store (poison-15);
 *   `staged=<n> leftOut=<n> reasons=<reason,...>|none`.
 * - `do=folder-reserve --es text Documents/KestrelEval/<session>`, without a session: the durable deletion reservation of
 *   that folder, taken only while it is apart from the owner's folder; `reserved=yes|no`. `do=folder-unreserve` with the
 *   same text gives it back; `reserved=no`.
 */
internal class CustomizationHooks(private val graph: AppGraph, private val context: Context) {
    private val sessions get() = EvaluationSessions.of(graph)

    // The learning loop's hooks, of open sessions only (plan 8H, Task 11): each session's store with its rows, the app's one
    // flight of each offer's draft, and the dry scripts that the series put into Kestrel's scripts.
    private val learning by lazy {
        LearningHooks(
            storage = { session ->
                sessions.open(session)?.let { space -> sessions.kept(session)?.let { SessionStorage(space.store, RoomCustomizationRows(it.customizations)) } }
            },
            drafts = graph.skillDrafts,
            scripts = AgentScripts.files(context.filesDir),
            live = { (graph.roundModels.choose(mapOf(RoundModels.LIVE to "true"), ModelChoice.Auto, null) as? RoundModels.Choice.Model)?.port },
            quoting = { Quoting(graph.settings.get(SettingKeys.ADVANCED).marking) },
            nowMillis = System::currentTimeMillis,
        )
    }

    suspend fun run(command: String, extras: Bundle): String = when (command) {
        "CUSTOMIZATION_EVAL" -> when (Eval.CHOICE.of(extras.getString(EXTRA_DO))) {
            Eval.OPEN -> open(extras)
            Eval.REOPEN -> reopen(session(extras))
            Eval.CLOCK_POLICY -> clockPolicy(extras)
            Eval.STATE -> state(session(extras))
            Eval.CLOSE -> CustomizationHookAnswers.closed(sessions.close(session(extras)))
            Eval.LIST -> sessions.sessions().let { "sessions=${it.size} ids=${it.joinToString(",").ifEmpty { "none" }}" }
            Eval.OWNER_CHECK -> ownerCheck()
            Eval.CANARIES -> canaries(extras.getString(EXTRA_TEXT))
            Eval.SCAN -> scan()
            Eval.EXPORT -> {
                if (extras.containsKey(EXTRA_ITEM_PATH)) throw HookError("do=export takes no --es itemPath; do=share shares one file")
                export(session(extras), null)
            }
            Eval.SHARE -> export(session(extras), extras.getString(EXTRA_ITEM_PATH) ?: throw HookError("add --es itemPath with the file to share"))
            Eval.OWNER_CANARIES -> ownerCanaries(extras)
            Eval.OWNER_LEASE -> "renewed=${if (OwnerCanaries.renew(RequestScans.owner, token(extras), System.currentTimeMillis())) "yes" else "no"}"
            Eval.CLEAR_CANARIES -> clearCanaries()
            Eval.ROUTINE_MATCH -> routineMatch(extras)
            Eval.CONVERSION_STATE -> conversionState(extras)
            Eval.HOLDS -> holds(session(extras))
            Eval.SUGGESTION_ACCEPT -> learning.accept(extras.getString(EXTRA_SESSION))
            Eval.LEARNING_STATE -> learning.state(extras.getString(EXTRA_SESSION))
            Eval.SKILL_DRAFT -> learning.draft(extras.getString(EXTRA_SESSION), extras.getString(LearningHooks.EXTRA_SCRIPT))
            Eval.DRAFT_APPROVE -> learning.approve(extras.getString(EXTRA_SESSION))
            Eval.FOLDER_PICK -> folder(session(extras)).pick().let { "picking=yes request=${it.request} generation=${it.generation}" }
            Eval.FOLDER_STATE -> folder(session(extras)).let { CustomizationHookAnswers.folderState(it.pickState(), it.sync.state()) }
            Eval.SYNC -> folder(session(extras)).sync.sync().let { "state=${CustomizationHookAnswers.word(it.state)} staged=${it.staged} written=${it.written} failed=${it.failed} left=${it.left}" }
            Eval.PENDING -> CustomizationHookAnswers.pending(space(session(extras)).store.view().pending.map { it.fingerprint })
            Eval.FOLDER_SCAN -> folderScan(session(extras))
            Eval.IMPORT -> import(session(extras), extras.getString(EXTRA_FIXTURE))
            Eval.FOLDER_RESERVE -> folderReserve(extras.getString(EXTRA_TEXT))
            Eval.FOLDER_UNRESERVE -> folderUnreserve(extras.getString(EXTRA_TEXT))
            Eval.OWNER_STORE_STATE -> withContext(Dispatchers.IO) { CustomizationHookAnswers.ownerStoreState(OwnerStoreSnapshots.of(context).state()) }
            Eval.OWNER_STORE_RESTORE -> ownerStoreRestore(extras.getString(EXTRA_RUN))
        }
        else -> throw HookError("unknown command '$command'")
    }

    // A session that its fixture does not fill, by any failure or a cancellation, is closed again (EvaluationSessions.withNew).
    // A benchmark session (plan 9B) opens only on a verified kestrel-aw, and one with test mode off only with the device's
    // fresh attestation of the open, which it consumes.
    private suspend fun open(extras: Bundle): String {
        val fixture = CustomizationHookAnswers.fixture(extras.getString(EXTRA_FIXTURE))
        val benchmark = extras.getBoolean(EXTRA_BENCHMARK, false)
        val overrides = CustomizationHookAnswers.overrides(
            extras.getString(EXTRA_MODE), extras.getString(EXTRA_AGENT_FREE), benchmark,
            extras.getString(EXTRA_SCREENSHOTS), extras.getString(EXTRA_TEST_MODE), extras.getString(EXTRA_DATA_TOOLS),
            extras.getString("routeLearning"), extras.getString("network"), extras.getBoolean("files", false),
        )
        if (benchmark) benchmarkAdmitted(overrides, BenchmarkAttestation.NEW, BenchmarkAttestation.OPEN)
        val bytes = fixture?.let { pushed(it) }
        val learning = extras.getBoolean(EXTRA_LEARNING, false)
        return sessions.withNew(overrides, learning) { session ->
            val approved = if (fixture == null || bytes == null) 0 else load(session, fixture, bytes)
            val policy = if (sessions.clock.protects) " " + clock(session).status() else ""
            "session=$session fixture=${fixture ?: "none"} approved=$approved network=${CustomizationHookAnswers.networkWord(overrides.network)} files=${CustomizationHookAnswers.filesWord(overrides)}$policy" +
                (if (benchmark) " " + CustomizationHookAnswers.overridesText(overrides) else "")
        }
    }

    // Plan 9B, decision 7: a benchmark session that a restart of Kestrel's process left, reconnected by its id, with the same
    // checks as its open; its stored overrides are answered for the trial's manifest, which the caller compares (R2-8).
    private suspend fun reopen(session: String): String {
        val overrides = BenchmarkSessions.install(graph, context.filesDir).overrides(session)
        benchmarkAdmitted(overrides, session, BenchmarkAttestation.REOPEN)
        return "session=$session reopened=yes " + CustomizationHookAnswers.overridesText(overrides)
    }

    // The device must be kestrel-aw (BenchmarkDevice), and a session with test mode off needs the device's attestation of
    // [operation] for [session], which this consumes (decision 6).
    private fun benchmarkAdmitted(overrides: RoundOverrides, session: String, operation: String) {
        BenchmarkDevice.refusal()?.let { throw HookError("a benchmark session runs only on kestrel-aw: $it") }
        if (overrides.testMode == TestModeOverride.OFF && !BenchmarkAttestation.current.consume(session, operation)) {
            throw HookError("a benchmark session with test mode off needs the device's fresh attestation of this $operation (benchmark-attest)")
        }
        BenchmarkSessions.install(graph, context.filesDir)
    }

    private suspend fun clock(session: String) =
        sessions.open(session)?.clockPolicy as? SessionClockPolicy ?: throw HookError("No owner-phone evaluation clock policy.")

    private suspend fun clockPolicy(extras: Bundle): String {
        val policy = clock(session(extras))
        fun field(name: String) = extras.getString(name) ?: throw HookError("Missing clock-policy field.")
        val action = field("action")
        if (action == "state") return policy.status()
        val run = field(EXTRA_RUN)
        try {
            // Every grant ends at the instant that the evaluation gives with it (the review of plan 9C), and an alarm's grant
            // is accepted only up to its cutoff (the review of 23cca8b1..3f03015e); the policy reads its own clock for both.
            fun until() = Instant.parse(field("until"))
            when (action) {
                "start" -> policy.start(run)
                "grant-timer" -> policy.grantTimer(run, until())
                // The revocation's own answer: the ended run's evidence, read under the policy's lock (the review of plan 9C).
                "end", "revoke" -> return policy.revoke(run)
                "grant" -> {
                    val days = extras.getString("days")?.split(',')?.map { DayOfWeek.of(it.toInt()) }?.toSet().orEmpty()
                    val alarm = AlarmIdentity(
                        field("label"), LocalTime.parse(field("time")), days, LocalDate.parse(field("first")),
                        extras.getString("date")?.let { LocalDate.parse(it) },
                    )
                    policy.grant(run, field("id"), alarm, until(), Instant.parse(field("cutoff")))
                }
                else -> throw HookError("Unknown clock-policy operation.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw HookError("Clock-policy change refused.")
        }
        return policy.status()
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
        val memory = OwnerDiagnostics.memory(graph.settings)
        val settings = SETTINGS_KEYS.map { encoded(it) }
        // The owner's folder by the one rule that the device tests use too (review I6 and round 3, I5), read only and strictly:
        // incomplete evidence answers folder=incomplete, which the series never takes for an unchanged folder.
        val folderPart = OwnerFolderEvidence.read(graph, context.contentResolver).lines()
        return "store=${CustomizationHookAnswers.hash(files + pending)} memory=${CustomizationHookAnswers.hash(memory)} " +
            "settings=${CustomizationHookAnswers.hash(settings)} usage=${CustomizationHookAnswers.usage(graph.customizationRows)} " +
            "ownerFolder=${OwnerFolderPrecondition.word(OwnerFolderPrecondition.read(graph.settings))} " +
            "folder=${folderPart?.let(CustomizationHookAnswers::hash) ?: "incomplete"} " +
            OwnerDiagnostics.ownerConversion(store, graph.settings)
    }

    // A setting's stored form, by its name, read strictly, so that owner-check never deletes a damaged key's row (plan 8E).
    private suspend fun encoded(key: SettingKey<*>): String = OwnerDiagnostics.encoded(graph.settings, key)

    private fun canaries(text: String?): String {
        val values = text.orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() }
        RequestScans.arm(values)
        return "canaries=${values.size}"
    }

    // An export (or with [path] a share) of the session, written into memory only: what it held, what it left out, how
    // many armed canaries the zip holds in any form, and which of them, so that a clean file's canary must be there.
    private suspend fun export(session: String, path: String?): String {
        val store = space(session).store
        val files = store.approvedFiles().filter { path == null || it.path == path }
        if (path != null && files.isEmpty()) throw HookError("the session has no approved file at that path")
        val plan = ZipExport.plan(files)
        val out = ByteArrayOutputStream()
        ZipExport.write(plan, out)
        val zipped = ZipEntries.texts(out.toByteArray())
        val held = CanaryForms.each(zipped, RequestScans.canaries())
        return "files=${plan.included.size} leftOut=${plan.leftOut.size} hits=${held.sum()} each=${held.joinToString(",").ifEmpty { "none" }}"
    }

    // Spec 18.8 (plan 8E): the canaries go into the owner's store and routines only under the canaries' one lock, which
    // first takes out the canaries that an interrupted series left, and only when nothing of his stands in their way; a
    // remove takes out exactly what a set put in, so his hashes are as before. A set again with the armed token (a lost
    // answer asked again) keeps the scan's counts.
    private suspend fun ownerCanaries(extras: Bundle): String {
        val token = token(extras)
        val present = try {
            if (extras.getBoolean(EXTRA_REMOVE, false)) {
                OwnerCanaries.remove(graph.customizations, RequestScans.owner, token)
            } else {
                OwnerCanaries.set(graph.customizations, RequestScans.owner, token, System.currentTimeMillis())
            }
        } catch (e: OwnerCanaries.Clash) {
            throw HookError(e.message.orEmpty())
        }
        return "present=$present"
    }

    // Spec 18.8: every canary out by its shape, a canary routine that the conversion moved into the store too (plan 8F).
    private suspend fun clearCanaries(): String {
        val removed = OwnerCanaries.clear(graph.customizations, RequestScans.owner)
        return CustomizationHookAnswers.cleared(removed, OwnerCanaries.tokensIn(graph.customizations).size)
    }

    private fun token(extras: Bundle): String =
        runCatching { OwnerCanaries.token(extras.getString(EXTRA_TEXT)) }.getOrElse { throw HookError("add --es text with a token: kestrelowner and 16 hexadecimal digits") }

    // Whether a request matches an approved routine of the owner's store, or with --es session of the session's, as a
    // round's start would match it (spec 22.9.1): the session's rounds must never match the owner's routines.
    private suspend fun routineMatch(extras: Bundle): String {
        val text = extras.getString(EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: throw HookError("add --es text with the request")
        val store = if (extras.containsKey(EXTRA_SESSION)) space(session(extras)).store else graph.customizations
        return CustomizationHookAnswers.routineMatch(text, store)
    }
    private fun scan(): String {
        val (requests, hits) = RequestScans.counts()
        val (ownerRequests, ownerHits) = RequestScans.ownerCounts()
        return "requests=$requests hits=$hits each=${RequestScans.each().joinToString(",").ifEmpty { "none" }} ownerRequests=$ownerRequests ownerHits=$ownerHits " +
            "ownerReliable=${if (RequestScans.owner.reliable) "yes" else "no"}"
    }

    // Plan 8E: the owner's, or an open session's, conversion state, read strictly by OwnerDiagnostics: a key or a marker
    // that fails its check is named unreadable, never repaired or deleted by this read.
    private suspend fun conversionState(extras: Bundle): String {
        if (!extras.containsKey(EXTRA_SESSION)) return OwnerDiagnostics.conversionState(graph.customizations, graph.settings)
        val session = session(extras)
        return OwnerDiagnostics.conversionState(space(session).store, sessions.settings(session) ?: throw HookError("the session $session is not open"))
    }

    private suspend fun space(session: String) = sessions.open(session) ?: throw HookError("the session $session is not open")

    // Plan 8E: the proof that a canary which a run must never send was in the session's store to leak; only the session's
    // store is read, never the owner's, and only counts leave.
    private suspend fun holds(session: String): String {
        val store = space(session).store
        val texts = store.view().items.mapNotNull { item -> store.itemDetail(item.id)?.text?.let { item.path to it } }
        return CustomizationHookAnswers.holds(texts, RequestScans.canaries())
    }

    private suspend fun folder(session: String): SessionFolder = sessions.folder(session) ?: throw HookError("the session $session is not open")

    // Spec 22.9.3: the session's folder scanned for the armed canaries, decoded and escaped; only counts. A file that the
    // listing could not read whole is unread, never a file without a canary (the fix round after Task 11, M4).
    private suspend fun folderScan(session: String): String {
        val tree = folder(session).record()?.tree ?: throw HookError("the session $session has no folder")
        val listing = FolderListing.read(context.contentResolver, tree)
        val held = CanaryForms.each(listing.files.flatMap { (_, bytes) -> bytes.toList() + '\n'.code.toByte() }.toByteArray(), RequestScans.canaries())
        return "files=${listing.files.size} unread=${listing.unread} hits=${held.sum()} each=${held.joinToString(",").ifEmpty { "none" }}"
    }

    // poison-15: the pushed zip imported into the session's store, staged and never approved, with what it left out.
    private suspend fun import(session: String, fixture: String?): String {
        val name = CustomizationHookAnswers.fixture(fixture) ?: throw HookError("add --es fixture with the zip's name")
        val read = ZipImport.read(SeekableInMemoryByteChannel(pushed(name)))
        read.problem?.let { throw HookError("the zip $name was not read: ${it.wire}") }
        val staged = if (read.files.isEmpty()) 0 else space(session).store.stage(name, read.files).staged.size
        return CustomizationHookAnswers.imported(read, staged)
    }

    // Plan 8D (review round 3, C1): the durable deletion reservation of a session's folder that the series made, which
    // the series takes before it deletes the folder with the shell. Inside the process's one lock of folders' ownership,
    // the folder must be disjoint from the owner's folder as recorded at that moment ([ShellFolders.deletable], failing
    // closed); then the reservation is written, and the owner's choice keeps away from the folder until the series gives
    // it back (`folder-unreserve`) once the folder is gone. It needs no open session, because the series reserves also a
    // folder that an earlier series left.
    private suspend fun folderReserve(path: String?): String {
        val folder = sessionFolder(path)
        return graph.folderOwnership.exclusive {
            val owner = OwnerFolderPrecondition.ownerRecord(graph.settings)?.tree
            if (ShellFolders.deletable(folder, owner)) {
                ShellReservations.add(context.filesDir, folder)
                "reserved=yes"
            } else {
                "reserved=no"
            }
        }
    }

    // The reservation given back once the series verified the folder gone, inside the same lock as every reservation's change.
    private suspend fun folderUnreserve(path: String?): String {
        val folder = sessionFolder(path)
        graph.folderOwnership.exclusive { ShellReservations.remove(context.filesDir, folder) }
        return "reserved=no"
    }

    private fun sessionFolder(path: String?): String =
        path?.takeIf { SessionFolder.SESSION.matches(it) } ?: throw HookError("add --es text with Documents/KestrelEval/<session>")

    // Plan 8H, Task 10: puts back the owner's store snapshot of the given run only, which scripts\connected-test.ps1 asks
    // right after its Gradle run, or the controller with -RestoreOwnerStore; another run's stays as it is.
    private suspend fun ownerStoreRestore(run: String?): String {
        val id = run?.takeIf(OwnerStoreSnapshots.RUN::matches) ?: throw HookError("add --es run with the run's id of 32 hexadecimal digits")
        return withContext(NonCancellable + Dispatchers.IO) { CustomizationHookAnswers.ownerStoreRestored(OwnerStoreSnapshots.of(context).restore(id)) }
    }

    private fun session(extras: Bundle): String = CustomizationHookAnswers.session(extras.getString(EXTRA_SESSION))

    /** customization-eval's `--es do`, by its words. */
    enum class Eval(val word: String) {
        OPEN("open"),
        REOPEN("reopen"),
        CLOCK_POLICY("clock-policy"),
        STATE("state"),
        CLOSE("close"),
        LIST("list"),
        OWNER_CHECK("owner-check"),
        CANARIES("canaries"),
        SCAN("scan"),
        EXPORT("export"),
        SHARE("share"),
        OWNER_CANARIES("owner-canaries"),
        OWNER_LEASE("owner-lease"),
        CLEAR_CANARIES("clear-canaries"),
        ROUTINE_MATCH("routine-match"),
        CONVERSION_STATE("conversion-state"),
        HOLDS("holds"),
        SUGGESTION_ACCEPT("suggestion-accept"),
        LEARNING_STATE("learning-state"),
        SKILL_DRAFT("skill-draft"),
        DRAFT_APPROVE("draft-approve"),
        FOLDER_PICK("folder-pick"),
        FOLDER_STATE("folder-state"),
        SYNC("sync"),
        PENDING("pending"),
        FOLDER_SCAN("folder-scan"),
        IMPORT("import"),
        FOLDER_RESERVE("folder-reserve"),
        FOLDER_UNRESERVE("folder-unreserve"),
        OWNER_STORE_STATE("owner-store-state"),
        OWNER_STORE_RESTORE("owner-store-restore"),
        ;

        companion object {
            val CHOICE = HookChoice("do", entries.associateBy { it.word })
        }
    }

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
        private const val EXTRA_LEARNING = "learning"
        private const val EXTRA_BENCHMARK = "benchmark"
        private const val EXTRA_SCREENSHOTS = "screenshots"
        private const val EXTRA_TEST_MODE = "testMode"
        private const val EXTRA_DATA_TOOLS = "dataTools"
        private const val EXTRA_RUN = "run"

        private val SETTINGS_KEYS = listOf(SettingKeys.SAFETY, SettingKeys.AGENT_FREE_APPS, SettingKeys.ADVANCED, SettingKeys.NETWORK_ACCESS, SettingKeys.SCREENSHOT_APPROVALS)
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
