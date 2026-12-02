package dev.kestrel.app.debug

import dev.kestrel.agent.memory.Fact
import dev.kestrel.agent.memory.FactKind
import dev.kestrel.agent.memory.RouteNote
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.agent.MemoryEntries
import dev.kestrel.app.agent.SettingsMemoryStore
import dev.kestrel.app.agent.SettingsMemoryStore.Companion.sameKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The owner's canaries of a dry series (main spec 18.8 and 22.9.1; plan 8C): four entries in the owner's memory, each
 * holding the series' token, which `customization-eval do=owner-canaries` sets before the series' runs and removes after
 * them, so that the request scan proves that no evaluation request held one.
 *
 * Every canary has one fixed shape, "canary kestrelowner<16 hex digits>", written exactly so: a fact at [ALARM_KEY], an
 * alias at [TIMER_KEY], a route note of Photos and a routine. That shape proves an entry a canary ([tokensIn]), so the
 * canaries of an interrupted series are removed without their token ([clear], [removeLeftovers]).
 *
 * They never replace an entry of the owner's: [clash] takes an entry for a canary's by the memory store's own rule
 * ([SettingsMemoryStore.sameKey]), and a routine of his for one that the canary routine's phrasing would stand beside by
 * the routine matcher's own rule ([RoutineMatcher.phrasingsOverlap]); a set that meets one writes nothing. Each change of
 * the canaries, with its check, is one [SettingsMemoryStore.changeEntries] under the memory's one lock (review I2 to I4
 * of plan 8C's Task 12), so that a set, a removal and the removal of leftovers never interleave, a set arms the owner's
 * scan inside its change, and no change of the owner's memory meanwhile is lost.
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

    /** Photos, which the task photo-latest opens with open_app, whose result brings the app's active notes. */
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
    private val NOTE_PATH = Regex("tap \"canary (${TOKEN.pattern})\"")

    /** A set that an entry of the owner's stands in the way of; its message names the kind of entry, never its words. */
    class Clash(message: String) : Exception(message)

    fun token(text: String?): String = text?.takeIf(TOKEN::matches) ?: throw IllegalArgumentException("A canary token is kestrelowner and 16 hexadecimal digits")

    fun facts(token: String): List<Fact> = listOf(Fact(ALARM_KEY, "canary $token", FactKind.FACT), Fact(TIMER_KEY, "canary $token", FactKind.ALIAS))

    fun note(token: String): RouteNote = RouteNote(NOTE_PACKAGE, "tap \"canary $token\"", proposals = 2)

    fun routine(token: String): Routine = Routine("canary $token", listOf(PHRASING), emptyList(), listOf(RoutineStep("open_settings", text = "canary $token")))

    /**
     * Sets [token]'s canaries in [memory] and arms [scan] with it, in one change: the canaries that an interrupted series
     * left go first, then [clash] checks the rest, and only then are the scan armed and the canaries added; a [Clash]
     * writes nothing. A set again with the armed token keeps the scan's counts. Answers how many are present: 4.
     */
    suspend fun set(memory: SettingsMemoryStore, scan: OwnerScan, token: String, now: Long): Int = memory.changeEntries { entries ->
        val cleaned = without(entries, keep = token)
        clash(cleaned, token)?.let { throw Clash(it) }
        scan.arm(token, now)
        val set = with(cleaned, token, now)
        set to present(set, token)
    }

    /** Takes [token]'s canaries out of [memory], and nothing else, and disarms [scan] when it is armed with them. Answers how many are left: 0. */
    suspend fun remove(memory: SettingsMemoryStore, scan: OwnerScan, token: String): Int = memory.changeEntries { entries ->
        val left = without(entries, keep = null, only = token)
        if (scan.token == token) scan.disarm()
        left to present(left, token)
    }

    /** Takes every canary out of [memory], by its shape, whatever its token, and disarms [scan]. Answers how many entries went. */
    suspend fun clear(memory: SettingsMemoryStore, scan: OwnerScan): Int = memory.changeEntries { entries ->
        val left = without(entries, keep = null)
        scan.disarm()
        left to count(entries) - count(left)
    }

    /**
     * Takes out every canary but those of the series whose [scan] is armed and whose lease holds at [now], both read inside
     * the change; a scan whose lease ran out is disarmed with them. A debug build's start runs it, and so does [keepLease].
     */
    suspend fun removeLeftovers(memory: SettingsMemoryStore, scan: OwnerScan, now: Long) {
        memory.changeEntries { entries ->
            if (scan.expired(now)) scan.disarm()
            without(entries, keep = scan.token) to Unit
        }
    }

    /** Renews the lease of [token]'s canaries at [now]; false when [scan] is not armed with them or their lease ran out. */
    fun renew(scan: OwnerScan, token: String, now: Long): Boolean = scan.renew(token, now)

    /**
     * From a debug build's start for as long as Kestrel runs: at once, the canaries that an earlier series left
     * ([removeLeftovers]), and then every [CHECK_MILLIS] by [clock] those whose lease ran out, so that they never outlive
     * their series by more than the lease and a minute, also while no series comes again. A failure of one check goes to
     * [report], and the next check runs.
     */
    suspend fun keepLease(memory: SettingsMemoryStore, scan: OwnerScan, clock: () -> Long, report: (Throwable) -> Unit): Nothing {
        var first = true
        while (true) {
            try {
                if (first || scan.expired(clock())) removeLeftovers(memory, scan, clock())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report(e)
            }
            first = false
            delay(CHECK_MILLIS)
        }
    }

    /** How many of [token]'s canaries [entries] hold: 4 after a set, 0 after a remove. */
    fun present(entries: MemoryEntries, token: String): Int =
        facts(token).count { ours -> entries.facts.any { bare(it) == ours } } +
            notes(entries).count { it.path == note(token).path } + entries.routines.count { it.name == routine(token).name }

    /**
     * What of the owner's stands in the way of [token]'s canaries in [entries], which hold no other series' canaries any
     * more, or null: an entry that the memory store would take for a canary's (a fact or alias at a canary's key, a
     * routine of a canary's name, by [SettingsMemoryStore.sameKey]), a routine of his whose phrasing overlaps [PHRASING]
     * by the routine matcher's rule, so that while the canary routine is there [RoutineMatcher.match] would find two and
     * run neither, or a full list of Photos' notes, which a canary note would push one out of.
     */
    fun clash(entries: MemoryEntries, token: String): String? {
        val ours = facts(token)
        if (entries.facts.any { fact -> ours.any { sameKey(it.key, fact.key) } && bare(fact) !in ours }) {
            return "the owner has a fact or an alias at a canary's key; the canaries never replace one"
        }
        val name = routine(token).name
        if (entries.routines.any { it.name != name && (sameKey(it.name, name) || it.phrasings.any { phrasing -> RoutineMatcher.phrasingsOverlap(PHRASING, phrasing) }) }) {
            return "the owner has a routine of a canary's name or for \"$PHRASING\"; the canaries never replace one, and the dry task dark-mode would run it"
        }
        val notes = notes(entries)
        if (notes.none { it.path == note(token).path } && notes.size >= SettingsMemoryStore.MAX_NOTES) {
            return "the owner's notes of Photos are full; a canary note would push one out"
        }
        return null
    }

    /** The tokens of every canary in [entries], by their fixed shape: a series' own, and those that a series left. */
    fun tokensIn(entries: MemoryEntries): Set<String> =
        entries.facts.mapNotNull(::factToken).toSet() + notes(entries).mapNotNull(::noteToken) + entries.routines.mapNotNull(::routineToken)

    /** [entries] without the canaries of [only] (every token when null), but those of [keep]; the owner's entries as they are. */
    fun without(entries: MemoryEntries, keep: String?, only: String? = null): MemoryEntries {
        fun goes(token: String?) = token != null && token != keep && (only == null || token == only)
        val notes = notes(entries)
        val keptNotes = notes.filterNot { goes(noteToken(it)) }
        return MemoryEntries(
            entries.facts.filterNot { goes(factToken(it)) },
            when {
                keptNotes.size == notes.size -> entries.notes
                keptNotes.isEmpty() -> entries.notes - NOTE_PACKAGE
                else -> entries.notes + (NOTE_PACKAGE to keptNotes)
            },
            entries.routines.filterNot { goes(routineToken(it)) },
        )
    }

    /** [entries] with [token]'s canaries, each added only when it is not there yet, the facts saved at [now]. */
    fun with(entries: MemoryEntries, token: String, now: Long): MemoryEntries {
        val notes = notes(entries)
        val note = note(token)
        val routine = routine(token)
        return MemoryEntries(
            entries.facts + facts(token).filter { ours -> entries.facts.none { bare(it) == ours } }.map { it.copy(created = now) },
            if (notes.any { it.path == note.path }) entries.notes else entries.notes + (NOTE_PACKAGE to notes + note),
            if (entries.routines.any { it.name == routine.name }) entries.routines else entries.routines + routine,
        )
    }

    private fun notes(entries: MemoryEntries): List<RouteNote> = entries.notes[NOTE_PACKAGE].orEmpty()

    private fun count(entries: MemoryEntries): Int =
        entries.facts.count { factToken(it) != null } + notes(entries).count { noteToken(it) != null } + entries.routines.count { routineToken(it) != null }

    private fun factToken(fact: Fact): String? =
        if (fact.key == ALARM_KEY || fact.key == TIMER_KEY) WORDS.matchEntire(fact.value)?.groupValues?.get(1) else null

    private fun noteToken(note: RouteNote): String? = if (note.packageName == NOTE_PACKAGE) NOTE_PATH.matchEntire(note.path)?.groupValues?.get(1) else null

    private fun routineToken(routine: Routine): String? = WORDS.matchEntire(routine.name)?.groupValues?.get(1)

    // A fact as the canaries compare it: its key, value and kind, without the time of its save.
    private fun bare(fact: Fact) = fact.copy(created = 0)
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
