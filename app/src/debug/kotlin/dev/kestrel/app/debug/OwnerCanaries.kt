package dev.kestrel.app.debug

import dev.kestrel.agent.memory.Fact
import dev.kestrel.agent.memory.FactKind
import dev.kestrel.agent.memory.RouteNote
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.agent.SettingsMemoryStore
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The owner's canaries of a dry series (main spec 18.8 and 22.9.1; plan 8C): four entries in the owner's memory, each
 * holding the series' token, which `customization-eval do=owner-canaries` sets before the series' runs and removes after
 * them, so that the request scan proves that no evaluation request held one. They never replace an entry of the owner's:
 * [clash] names the entry of his that stands in the way, and the series stops before it sets anything. Every canary has
 * one fixed shape, "canary kestrelowner<16 hex digits>", by which [tokensIn] finds those that a series left when it ended
 * without its removal, so that the next set and a debug build's start remove them ([removeLeftovers]).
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

    /** A series' token, as `:tools:eval` makes it. */
    val TOKEN = Regex("kestrelowner[0-9a-f]{16}")

    private val WORDS = Regex("canary (${TOKEN.pattern})")
    private val NOTE_PATH = Regex("tap \"canary (${TOKEN.pattern})\"")

    fun token(text: String?): String = text?.takeIf(TOKEN::matches) ?: throw IllegalArgumentException("A canary token is kestrelowner and 16 hexadecimal digits")

    fun facts(token: String): List<Fact> = listOf(Fact(ALARM_KEY, "canary $token", FactKind.FACT), Fact(TIMER_KEY, "canary $token", FactKind.ALIAS))

    fun note(token: String): RouteNote = RouteNote(NOTE_PACKAGE, "tap \"canary $token\"", proposals = 2)

    fun routine(token: String): Routine = Routine("canary $token", listOf(PHRASING), emptyList(), listOf(RoutineStep("open_settings", text = "canary $token")))

    /** How many of the canaries are in the owner's memory: 4 after a set, 0 after a remove. */
    fun present(saved: List<Fact>, notes: List<RouteNote>, routines: List<Routine>, token: String): Int =
        facts(token).count { it in saved.map(::bare) } + notes.count { it.path == note(token).path } + routines.count { it.name == routine(token).name }

    /** What of the owner's stands in the way of the canaries, or null: a fact of his at a canary's key, or a full list of Photos' notes. */
    fun clash(saved: List<Fact>, notes: List<RouteNote>, routines: List<Routine>, token: String): String? {
        val ours = facts(token)
        if (saved.any { fact -> ours.any { it.key == fact.key } && bare(fact) !in ours }) return "the owner has a fact at a canary's key; the canaries never replace one"
        if (notes.none { it.path == note(token).path } && notes.size >= SettingsMemoryStore.MAX_NOTES) return "the owner's notes of Photos are full; a canary note would push one out"
        if (routines.any { it.name != routine(token).name && it.phrasings.any { phrasing -> phrasing.equals(PHRASING, ignoreCase = true) } }) {
            return "the owner has a routine for \"$PHRASING\"; the dry task dark-mode would run it"
        }
        return null
    }

    /** The tokens of every canary in the owner's memory, by their fixed shape: a series' own, and those that series left. */
    fun tokensIn(saved: List<Fact>, notes: List<RouteNote>, routines: List<Routine>): Set<String> =
        saved.filter { it.key == ALARM_KEY || it.key == TIMER_KEY }.mapNotNull { WORDS.matchEntire(it.value)?.groupValues?.get(1) }.toSet() +
            notes.mapNotNull { NOTE_PATH.matchEntire(it.path)?.groupValues?.get(1) } +
            routines.mapNotNull { WORDS.matchEntire(it.name)?.groupValues?.get(1) }

    /** Takes [token]'s canaries out of the owner's memory, each by the store's own change under its lock, and nothing else. */
    suspend fun remove(memory: SettingsMemoryStore, token: String) {
        val saved = memory.facts()
        facts(token).filter { ours -> saved.any { it.key == ours.key && it.value == ours.value } }.forEach { memory.deleteFact(it.key) }
        memory.deleteNote(note(token))
        memory.deleteRoutine(routine(token).name)
    }

    /** Takes every canary but [keep]'s out of the owner's memory: those that a series left when it ended without its removal. */
    suspend fun removeLeftovers(memory: SettingsMemoryStore, keep: String?) {
        val left = tokensIn(memory.facts(), memory.notes(NOTE_PACKAGE), memory.routines()) - setOfNotNull(keep)
        left.forEach { remove(memory, it) }
    }

    // A fact as the canaries compare it: its key, value and kind, without the time of its save.
    private fun bare(fact: Fact) = fact.copy(created = 0)
}

/**
 * The owner's scan (main spec 18.8; plan 8C): the token of the canaries that a series set in the owner's memory, how many
 * requests it read since, and how many held the token. A debug build keeps it in its own [file] too, written whole on
 * each change, so that a restart of Kestrel during a series (`resume-after-death`) goes on counting where the old process
 * stopped; without a file it lives in memory only. Counts and the token only, never a request's text.
 */
internal class OwnerScan(private val file: File?) {
    private class State(val token: String, val requests: Int, val hits: Int)

    private val lock = Any()
    private var state: State? = file?.let(::read)

    val token: String? get() = synchronized(lock) { state?.token }

    /** Arms the scan with [token], or with null disarms it; arming again with the armed token keeps its counts. */
    fun arm(token: String?) = synchronized(lock) {
        if (token == null || token != state?.token) change(token?.let { State(it, 0, 0) })
    }

    fun counts(): Pair<Int, Int> = synchronized(lock) { (state?.requests ?: 0) to (state?.hits ?: 0) }

    /** Counts a request whose [texts] the scan read, and whether one held the token. */
    fun record(texts: List<String>) {
        synchronized(lock) {
            val now = state ?: return
            change(State(now.token, now.requests + 1, now.hits + if (CanaryForms.holds(texts, listOf(now.token))) 1 else 0))
        }
    }

    // The new state, in memory and in the file: written beside it and moved over it in one step, so that a crash leaves the old one.
    private fun change(next: State?) {
        state = next
        val file = file ?: return
        if (next == null) {
            file.delete()
            return
        }
        val written = File(file.path + ".new")
        written.writeText("${next.token} ${next.requests} ${next.hits}\n")
        Files.move(written.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    override fun toString(): String = "OwnerScan(armed=${state != null})"

    companion object {
        /** The file's name in Kestrel's files folder. */
        const val FILE = "owner-scan"

        private val LINE = Regex("(${OwnerCanaries.TOKEN.pattern}) (\\d+) (\\d+)")

        private fun read(file: File): State? = file.takeIf { it.isFile }?.readText()?.trim()?.let(LINE::matchEntire)?.destructured
            ?.let { (token, requests, hits) -> State(token, requests.toInt(), hits.toInt()) }
    }
}
