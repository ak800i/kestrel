package dev.kestrel.app.debug

import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.agent.SettingsMemoryStore
import dev.kestrel.app.agent.SettingsMemoryStore.Companion.sameKey
import dev.kestrel.app.agent.UnreadableSettingException
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.privacy.settings.SettingsTables
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The owner's canaries of a dry series (main spec 18.8 and 22.9.1; plans 8C and 8E): four entries of the owner's, each
 * holding the series' token, which `customization-eval do=owner-canaries` sets before the series' runs and removes after
 * them, so that the request scan proves that no evaluation request held one. They are the one sanctioned write of a hook
 * into the owner's store (the controller's decision of plan 8D's review round 3, kept by plan 8E).
 *
 * Every canary has one fixed shape, "canary kestrelowner<16 hex digits>", written exactly so. From plan 8E on the owner's
 * facts, aliases and route notes live in his store, so the canaries do too: a fact at [ALARM_KEY] and an alias at
 * [TIMER_KEY] in one private memory item ([memoryPath]), and a route of Photos in one private instructions item
 * ([routesPath]), each a path that holds the token and that no owner's item has; and a routine beside his routines in
 * [SettingsMemoryStore] (until plan 8F). Their items are private, so that no export, share or folder ever holds them, and
 * a removal deletes them whole, so that no revision of an owner's own item is ever made by a canary. The token of an item
 * is its path's ([tokenOfPath]) and of a routine its name's, so the canaries of an interrupted series are removed without
 * their token ([clear], [removeLeftovers]). A removal is the store's one deletion ([CustomizationStore.delete]), which
 * keeps as ignored versions only bytes that can be outside the store (`Decoded.leave`); a canary's item is private, never
 * published and from no folder or import, so its removal leaves nothing behind (review M2 of Task 11).
 *
 * They never stand beside an entry of the owner's that a run would take for theirs: [clash] takes his fact or alias for a
 * canary's by the shared key rule of the memory ([MemoryKeys]), and a routine of his for one that the canary routine's
 * phrasing would stand beside by the routine matcher's own rule ([RoutineMatcher.phrasingsOverlap]); a set that meets one
 * writes nothing. Each operation runs under the canaries' one lock (review I2 to I4 of plan 8C's Task 12), so that a set,
 * a removal and the removal of leftovers never interleave. A set checks and writes inside one change of the owner's
 * routines ([SettingsMemoryStore.changeEntriesComparing]), and inside it one transaction of his store
 * ([CustomizationStore.kestrelWrites]), which checks his memory, arms the owner's scan and writes the canaries' items: so
 * an edit of his is either before the check, which refuses the set, or after the writes (review C2 of Task 11). The
 * routine canary is written last, in one transaction of his settings that refuses when his routines changed since the
 * change read them, or are converted (review I1 of plan 8F's Task 5).
 *
 * Plan 8C's series kept their canaries in the old memory keys, which Kestrel's start converts into the owner's store
 * (plan 8E); [removeFromOldKeys] takes them out of those keys before that conversion runs, so that none becomes an entry of
 * his (review I2 of Task 11).
 *
 * The owner's routines wait for their conversion in 1.1.0's key (plan 8F), so they are read strictly
 * ([SettingsMemoryStore.entries], [SettingsMemoryStore.changeEntries]): a row that cannot be read is never changed. A set
 * then refuses before anything, as it does when his routines are converted or the markers cannot be read
 * ([SettingsMemoryStore.writableEntries]), a removal still takes the store's canaries out and names the routines unreadable
 * ([CanaryRemoval.unreadable]), and the lease's cleanup reports it and goes on with the store's canaries (review C1).
 *
 * They hold a lease of [LEASE_MILLIS] (review N1 of the re-check of plan 8C's Task 12): the series renews it before each
 * run ([renew]), and canaries whose series did not come back within it, as after the PC died or the cable came out, go
 * at the next opportunity: the next start of Kestrel ([removeLeftovers]), the next series ([clear]), or the check that
 * runs every [CHECK_MILLIS] while Kestrel runs ([keepLease]).
 */
internal object OwnerCanaries {
    /** A fact's key that the task alarm's request ("set an alarm for … tomorrow morning") names. */
    const val ALARM_KEY = "tomorrow morning"

    /** An alias's key that the task timer's request ("start a 5 minute timer") names. */
    const val TIMER_KEY = "5 minute timer"

    /** Photos, which the task photo-latest opens with open_app, whose app instructions bring the route canary. */
    const val NOTE_PACKAGE = "com.google.android.apps.photos"

    /** The task dark-mode's request, which the owner's routine would match if the round read his routines. */
    const val PHRASING = "turn on dark mode"

    /** How long the canaries stay without their series: longer than any one run of a series, which renews it before each. */
    const val LEASE_MILLIS = 60 * 60 * 1000L

    /** How often a running Kestrel checks the lease ([keepLease]). */
    const val CHECK_MILLIS = 60 * 1000L

    /** A series' token, as `:tools:eval` makes it. */
    val TOKEN = Regex("kestrelowner[0-9a-f]{16}")

    private val WORDS = Regex("canary (${TOKEN.pattern})")

    // Plan 8C's route canary in the old key route-notes.
    private val OLD_NOTE = Regex("tap \"canary (${TOKEN.pattern})\"")
    private val CANARY_PATH = Regex("(?:memory/canary-(${TOKEN.pattern})\\.md|instructions/canary-(${TOKEN.pattern})\\.instructions\\.md)")

    // A canary routine's item in a store: the one that a conversion makes of the routine canary (plan 8F), whose slug
    // is its name's.
    private val CANARY_ROUTINE_PATH = Regex("skills/canary-(${TOKEN.pattern})/routine\\.json")

    // The canaries' one lock: one operation at a time, whatever store it is given.
    private val lock = Mutex()

    /** A set that an entry of the owner's stands in the way of; its message names the kind of entry, never its words. */
    class Clash(message: String) : Exception(message)

    fun token(text: String?): String = text?.takeIf(TOKEN::matches) ?: throw IllegalArgumentException("A canary token is kestrelowner and 16 hexadecimal digits")

    /** The owner's fact and alias canaries' item: a private memory file of his store (plan 8E). */
    fun memoryPath(token: String): String = "memory/canary-$token.md"

    /** The owner's route canary's item: a private instructions file of his store whose scope is Photos (plan 8E). */
    fun routesPath(token: String): String = "instructions/canary-$token.instructions.md"

    /** The token of a canary's item by its path, or null for any other path. */
    fun tokenOfPath(path: String): String? = CANARY_PATH.matchEntire(path)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }

    fun routine(token: String): Routine = Routine("canary $token", listOf(PHRASING), emptyList(), listOf(RoutineStep("open_settings", text = "canary $token")))

    // The memory item's entries: the fact and the alias at their keys.
    private fun entries(token: String): List<MemoryEntry> = listOf(MemoryEntry.Fact(ALARM_KEY, "canary $token"), MemoryEntry.Alias(TIMER_KEY, "canary $token"))

    // The items' texts: the fact and the alias at their keys; the route under "Routes" of Photos' scope.
    private fun memoryText(token: String) = entries(token).joinToString("") { EntryText.line(it) + "\n" }

    private fun routesText(token: String) = "---\napplyTo: 'app:$NOTE_PACKAGE'\n---\n## Routes\n- tap \"canary $token\"\n"

    /**
     * Sets [token]'s canaries in the owner's [store] and [memory] and arms [scan] with it, under the canaries' one lock: the
     * canaries that an interrupted series left go first, then [clash] checks the owner's entries, and only then is the scan
     * armed and what is missing written; a [Clash] writes nothing. A set again with the armed token keeps the scan's counts.
     * When the owner's routines cannot be read, it refuses before anything with [UnreadableSettingException], and so it
     * does when they are converted, with [dev.kestrel.app.agent.RoutineWriteRefusedException] (plan 8F).
     * Answers how many are present: 4.
     */
    suspend fun set(store: CustomizationStore, memory: SettingsMemoryStore, scan: OwnerScan, token: String, now: Long): Int = lock.withLock {
        // Plan 8F: the strict read of the owner's routines refuses before anything when their row cannot be read or they
        // take no write.
        memory.writableEntries()
        removeIn(store, memory) { it != token }
        memory.changeEntriesComparing { entries ->
            store.kestrelWrites { writes ->
                clash(writes.memory(), entries.routines, token)?.let { throw Clash(it) }
                scan.arm(token, now)
                val held = writes.paths()
                for ((path, text) in listOf(memoryPath(token) to memoryText(token), routesPath(token) to routesText(token))) {
                    if (path !in held) commit(writes, path, text)
                }
            }
            val routine = routine(token)
            entries.copy(routines = if (entries.routines.any { it.name == routine.name }) entries.routines else entries.routines + routine) to Unit
        }
        present(store, memory, token)
    }

    /**
     * Takes the canaries of plan 8C's shape out of the old memory keys, under the canaries' one lock, in one transaction of
     * the owner's [settings]: a fact or an alias at a canary's key whose value is "canary <token>", and a route note of
     * Photos `tap "canary <token>"`, whatever their token (plan 8C's leftover rule, applied once more before the old keys
     * end: a series of an earlier build cannot go on across the conversion). A debug build's start runs it before the
     * owner's conversion (review I2 of Task 11). A key that cannot be read is left as it is, as the conversion leaves it.
     * Answers how many entries went.
     */
    suspend fun removeFromOldKeys(settings: suspend (change: (SettingsTables) -> Int) -> Int): Int = lock.withLock { settings(::fromOldKeys) }

    // The old keys without plan 8C's canaries; each key is written only when one went.
    private fun fromOldKeys(settings: SettingsTables): Int {
        var removed = 0
        (settings.read(LegacyKeys.FACTS) as? StoredSetting.Value)?.value?.let { facts ->
            val kept = facts.filterNot { (it.key == ALARM_KEY || it.key == TIMER_KEY) && WORDS.matches(it.value) }
            if (kept.size != facts.size) settings.set(LegacyKeys.FACTS, kept)
            removed += facts.size - kept.size
        }
        (settings.read(LegacyKeys.ROUTE_NOTES) as? StoredSetting.Value)?.value?.let { byApp ->
            val notes = byApp[NOTE_PACKAGE].orEmpty()
            val kept = notes.filterNot { OLD_NOTE.matches(it.path) }
            if (kept.size != notes.size) settings.set(LegacyKeys.ROUTE_NOTES, if (kept.isEmpty()) byApp - NOTE_PACKAGE else byApp + (NOTE_PACKAGE to kept))
            removed += notes.size - kept.size
        }
        return removed
    }

    /**
     * Takes [token]'s canaries out of [store] and [memory], and nothing else, and disarms [scan] when it is armed with them.
     * Answers how many are left: 0. When the owner's routines cannot be read, the store's canaries still go, and it throws
     * [UnreadableSettingException], because whether the routine canary is left cannot be known.
     */
    suspend fun remove(store: CustomizationStore, memory: SettingsMemoryStore, scan: OwnerScan, token: String): Int = lock.withLock {
        val removal = removeIn(store, memory) { it == token }
        if (scan.token == token) scan.disarm()
        removal.unreadable?.let { throw it }
        present(store, memory, token)
    }

    /** Takes every canary out of [store] and [memory], by its shape, whatever its token, and disarms [scan]. Answers what went. */
    suspend fun clear(store: CustomizationStore, memory: SettingsMemoryStore, scan: OwnerScan): CanaryRemoval = lock.withLock {
        val removal = removeIn(store, memory) { true }
        scan.disarm()
        removal
    }

    /**
     * Takes out every canary but those of the series whose [scan] is armed and whose lease holds at [now], both read under
     * the canaries' lock; a scan whose lease ran out is disarmed with them. A debug build's start runs it, and so does
     * [keepLease]. Answers what went.
     */
    suspend fun removeLeftovers(store: CustomizationStore, memory: SettingsMemoryStore, scan: OwnerScan, now: Long): CanaryRemoval = lock.withLock {
        if (scan.expired(now)) scan.disarm()
        val keep = scan.token
        removeIn(store, memory) { it != keep }
    }

    /** Renews the lease of [token]'s canaries at [now]; false when [scan] is not armed with them or their lease ran out. */
    fun renew(scan: OwnerScan, token: String, now: Long): Boolean = scan.renew(token, now)

    /**
     * From a debug build's start for as long as Kestrel runs: at once, the canaries that an earlier series left
     * ([removeLeftovers]), and then every [CHECK_MILLIS] by [clock] those whose lease ran out, so that they never outlive
     * their series by more than the lease and a minute, also while no series comes again. A failure of one check goes to
     * [report], and so do the owner's routines when they cannot be read, beside which the store's canaries went; the next
     * check runs.
     */
    suspend fun keepLease(store: CustomizationStore, memory: SettingsMemoryStore, scan: OwnerScan, clock: () -> Long, report: (Throwable) -> Unit): Nothing {
        var first = true
        while (true) {
            try {
                if (first || scan.expired(clock())) removeLeftovers(store, memory, scan, clock()).unreadable?.let(report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report(e)
            }
            first = false
            delay(CHECK_MILLIS)
        }
    }

    /**
     * How many of [token]'s canaries the owner's [store] and [memory] hold: 4 after a set, 0 after a remove. Throws
     * [UnreadableSettingException] when his routines cannot be read.
     */
    suspend fun present(store: CustomizationStore, memory: SettingsMemoryStore, token: String): Int {
        val files = store.memory()
        return store.view().items.filter { tokenOfPath(it.path) == token }.sumOf { held(it.path, token, files) } +
            memory.entries().routines.count { it.name == routine(token).name }
    }

    /**
     * The tokens of every canary in the owner's [store] and [memory], by their fixed shape: a series' own, and those that a
     * series left. Throws [UnreadableSettingException] when his routines cannot be read.
     */
    suspend fun tokensIn(store: CustomizationStore, memory: SettingsMemoryStore): Set<String> =
        store.view().items.mapNotNull { tokenOfPath(it.path) }.toSet() + memory.entries().routines.mapNotNull(::routineToken)

    /**
     * What of the owner's stands in the way of [token]'s canaries, or null: a fact or alias of his memory [files] at a
     * canary's key by the shared key rule ([MemoryKeys.byKey], which folds the keys as a run does), in an item that is no
     * canary's, which a canary's would stand beside; a routine of a canary's name ([sameKey]); or one of his [routines]
     * whose phrasing overlaps [PHRASING] by the routine matcher's rule, so that while the canary routine is there
     * [RoutineMatcher.match] would find two and run neither.
     */
    fun clash(files: List<MemoryFile>, routines: List<Routine>, token: String): String? {
        val keys = MemoryKeys.byKey(files.filter { tokenOfPath(it.path) == null }).keys
        if (listOf(ALARM_KEY, TIMER_KEY).any { Normalizer.normalize(it) in keys }) {
            return "the owner has a fact or an alias at a canary's key; the canaries never stand beside one"
        }
        val name = routine(token).name
        if (routines.any { it.name != name && (sameKey(it.name, name) || it.phrasings.any { phrasing -> RoutineMatcher.phrasingsOverlap(PHRASING, phrasing) }) }) {
            return "the owner has a routine of a canary's name or for \"$PHRASING\"; the canaries never replace one, and the dry task dark-mode would run it"
        }
        return null
    }

    /**
     * How many canary routines a context holds, by their fixed shape (plan 8F): those among [routines], 1.1.0's key as a
     * strict read found it, and the canary routines' items of [store]; null when the key cannot be read. Read only.
     */
    suspend fun routinesIn(store: CustomizationStore, routines: StoredSetting<List<Routine>>): Int? {
        val settings = when (routines) {
            StoredSetting.Absent -> 0
            is StoredSetting.Unreadable -> return null
            is StoredSetting.Value -> routines.value.count { routineToken(it) != null }
        }
        return settings + store.view().items.count { CANARY_ROUTINE_PATH.matches(it.path) }
    }

    // Deletes the canary items and routines whose token [goes] takes, and only those; answers how many entries went. The
    // owner's routines that cannot be read stay as they are, and the store's canaries go all the same.
    private suspend fun removeIn(store: CustomizationStore, memory: SettingsMemoryStore, goes: (String) -> Boolean): CanaryRemoval {
        val files = store.memory()
        var removed = 0
        for (item in store.view().items) {
            val token = tokenOfPath(item.path)?.takeIf(goes) ?: continue
            if (store.delete(item.id, item.approved)) removed += held(item.path, token, files)
        }
        val routines = try {
            memory.changeEntries { entries ->
                val (gone, kept) = entries.routines.partition { routine -> routineToken(routine)?.let(goes) == true }
                entries.copy(routines = kept) to gone.size
            }
        } catch (e: UnreadableSettingException) {
            return CanaryRemoval(removed, e)
        }
        return CanaryRemoval(removed + routines, null)
    }

    // How many of [token]'s canaries the item at [path] holds: the memory item's fact and alias, or the route item.
    private fun held(path: String, token: String, files: List<MemoryFile>): Int =
        if (path == routesPath(token)) 1 else entries(token).count { entry -> files.any { it.path == path && entry in it.entries } }

    // Kestrel's own private revision of a canary's new item in the set's transaction; any other result fails the set, and
    // its transaction writes nothing.
    private fun commit(writes: CustomizationStore.KestrelWrites, path: String, text: String) {
        val result = writes.commit(OwnEdit(null, path, text, null), Privacy.PRIVATE)
        check(result is ChangeResult.Done) { "A canary's item was not written: ${result::class.simpleName}" }
    }

    private fun routineToken(routine: Routine): String? = WORDS.matchEntire(routine.name)?.groupValues?.get(1)
}

/**
 * What a removal of the owner's canaries did (plan 8F): how many entries went, and, when his routines could not be read,
 * why, so that the hook names them unreadable and the lease reports them. toString prints only counts.
 */
internal class CanaryRemoval(val removed: Int, val unreadable: UnreadableSettingException?) {
    override fun toString(): String = "CanaryRemoval(removed=$removed, routinesUnreadable=${unreadable != null})"
}

/**
 * The owner's scan (main spec 18.8; plan 8C): the token of the canaries that a series set in the owner's memory, when
 * their lease was last renewed, how many requests it read since, how many held the token, and whether its counts can be
 * trusted. A debug build keeps it in its own [file] too, written whole on each change before the change takes effect, so
 * that a restart of Kestrel during a series (`resume-after-death`) goes on counting where the old process stopped, and
 * the start keeps the armed series' canaries while their lease holds; without a file it lives in memory only. A write
 * that fails while a request is counted never fails the round's request: it goes to [report], and the scan is no longer
 * [reliable], so that the series fails at its end (review M5 of plan 8C's Task 12); the file then goes, which needs no
 * space, so that a restart cannot read its older counts as whole: it finds the scan disarmed, the start takes the
 * canaries out, and the series' end, which then reads no request, fails (review N3 of the re-check). Counts, times and
 * the token only, never a request's text.
 */
internal class OwnerScan(private val file: File?, private val report: (Throwable) -> Unit = {}) {
    private data class State(val token: String, val renewed: Long, val requests: Int, val hits: Int, val reliable: Boolean = true)

    private val lock = Any()
    private var state: State? = file?.let(::read)

    val token: String? get() = synchronized(lock) { state?.token }

    /** Whether the counts are whole: false once a write of the file failed. */
    val reliable: Boolean get() = synchronized(lock) { state?.reliable ?: true }

    /**
     * Arms the scan with [token] at [now]; arming again with the armed token keeps its counts and renews its lease. Throws
     * when its file cannot be written.
     */
    fun arm(token: String, now: Long) = synchronized(lock) {
        val armed = state
        change(if (armed?.token == token) armed.copy(renewed = now) else State(token, now, 0, 0))
    }

    /** Disarms the scan. Throws when its file cannot be deleted. */
    fun disarm() = synchronized(lock) { change(null) }

    /** Renews the lease of [token] at [now]; false when the scan is not armed with it, or its lease ran out. */
    fun renew(token: String, now: Long): Boolean = synchronized(lock) {
        val armed = state?.takeIf { it.token == token && !expired(it, now) } ?: return false
        change(armed.copy(renewed = now))
        true
    }

    /** Whether the scan is armed with a lease that ran out at [now]. */
    fun expired(now: Long): Boolean = synchronized(lock) { state?.let { expired(it, now) } ?: false }

    fun counts(): Pair<Int, Int> = synchronized(lock) { (state?.requests ?: 0) to (state?.hits ?: 0) }

    /** Counts a request whose [texts] the scan read, and whether one held the token; never throws. */
    fun record(texts: List<String>) {
        synchronized(lock) {
            val now = state ?: return
            val next = now.copy(requests = now.requests + 1, hits = now.hits + if (CanaryForms.holds(texts, listOf(now.token))) 1 else 0)
            try {
                change(next)
            } catch (e: Exception) {
                report(e)
                state = next.copy(reliable = false)
                file?.let { runCatching { Files.deleteIfExists(it.toPath()) }.onFailure(report) }
            }
        }
    }

    private fun expired(armed: State, now: Long) = now - armed.renewed >= OwnerCanaries.LEASE_MILLIS

    // The new state: first in the file, then in memory, so that a failed write leaves both as they were.
    private fun change(next: State?) {
        if (file != null) {
            if (next == null) {
                Files.deleteIfExists(file.toPath())
            } else {
                write(next)
            }
        }
        state = next
    }

    // Written beside the file and moved over it in one step, so that a crash leaves the old one.
    private fun write(next: State) {
        val file = file ?: return
        val written = File(file.path + ".new")
        written.writeText("${next.token} ${next.renewed} ${next.requests} ${next.hits} ${if (next.reliable) RELIABLE else UNRELIABLE}\n")
        Files.move(written.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    override fun toString(): String = "OwnerScan(armed=${state != null})"

    companion object {
        /** The file's name in Kestrel's files folder. */
        const val FILE = "owner-scan"

        private const val RELIABLE = "reliable"
        private const val UNRELIABLE = "unreliable"
        private val LINE = Regex("(${OwnerCanaries.TOKEN.pattern}) (\\d+) (\\d+) (\\d+) ($RELIABLE|$UNRELIABLE)")

        private fun read(file: File): State? = file.takeIf { it.isFile }?.readText()?.trim()?.let(LINE::matchEntire)?.destructured
            ?.let { (token, renewed, requests, hits, reliable) -> State(token, renewed.toLong(), requests.toInt(), hits.toInt(), reliable == RELIABLE) }
    }
}
