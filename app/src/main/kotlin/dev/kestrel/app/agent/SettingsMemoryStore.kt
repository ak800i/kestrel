package dev.kestrel.app.agent

import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.port.MemoryStore
import dev.kestrel.app.SettingKeys
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What remains of Kestrel's memory in its encrypted settings (design D22 and D23 of sub-project 5; plan 8E): the
 * routines, the counts of `finish` signatures and the names of the contacts that the last tasks found (at most
 * [MAX_FOUND], newest first, for the boost words of D32 item 44). Names of routines match after `Normalizer`, so "Call
 * Mom" replaces "call mom". The screenshot approvals are plan 5C's: [approved] and [approve] read the app graph's
 * functions at each call. [deleteOldMemory] is the context's store's deletion of 1.1.0's old memory keys
 * (`CustomizationStore.deleteOldMemory`), which "Delete all memory" runs too (Task 13's review of plan 8E). One writer at
 * a time.
 */
internal class SettingsMemoryStore(
    private val settings: SettingsStore,
    private val deleteOldMemory: suspend () -> Unit,
    private val approved: suspend (packageName: String, providerId: String) -> Boolean,
    private val approve: suspend (packageName: String, providerId: String) -> Unit,
) : MemoryStore {
    private val writes = Mutex()

    override suspend fun addFoundContacts(names: List<String>) =
        change(SettingKeys.FOUND_CONTACTS) { found -> (names.reversed() + found).distinctBy { Normalizer.normalize(it) }.take(MAX_FOUND) }

    override suspend fun screenshotApproved(packageName: String, providerId: String): Boolean = approved(packageName, providerId)

    override suspend fun approveScreenshots(packageName: String, providerId: String) = approve(packageName, providerId)

    override suspend fun routines(): List<Routine> = settings.get(SettingKeys.ROUTINES)

    override suspend fun saveRoutine(routine: Routine) =
        change(SettingKeys.ROUTINES) { routines -> routines.filterNot { sameKey(it.name, routine.name) } + routine }

    override suspend fun countSignature(signature: String): Int {
        var count = 0
        change(SettingKeys.ROUTINE_SIGNATURES) { counts ->
            count = (counts[signature] ?: 0) + 1
            counts + (signature to count)
        }
        return count
    }


    /**
     * The Memory page's edit of the routine called [oldName] into [routine]'s name and phrasings, in one change under the
     * lock (task-5b-16-review M2): the stored routine keeps its slots and steps and its place; another routine with the new
     * name gives way to it, as a save does. A routine that is gone meanwhile is stored as [routine].
     */
    suspend fun replaceRoutine(oldName: String, routine: Routine) = change(SettingKeys.ROUTINES) { routines ->
        val stored = routines.firstOrNull { sameKey(it.name, oldName) }
        val edited = stored?.copy(name = routine.name, phrasings = routine.phrasings) ?: routine
        val kept = routines.filter { it === stored || (!sameKey(it.name, oldName) && !sameKey(it.name, routine.name)) }
        if (stored != null) kept.map { if (it === stored) edited else it } else kept + edited
    }

    suspend fun deleteRoutine(name: String): Boolean {
        var found = false
        change(SettingKeys.ROUTINES) { routines -> routines.filterNot { sameKey(it.name, name) }.also { found = it.size < routines.size } }
        return found
    }

    suspend fun signatures(): Map<String, Int> = settings.get(SettingKeys.ROUTINE_SIGNATURES)

    suspend fun foundContacts(): List<String> = settings.get(SettingKeys.FOUND_CONTACTS)

    /**
     * "Delete all memory" (spec 5.1 goal 4; design D22): 1.1.0's facts, aliases and route notes that no conversion moved
     * yet, in one transaction that marks their domains, so that no later conversion brings them back (Task 13's review of
     * plan 8E); then the routines, signatures and found contacts.
     */
    suspend fun deleteAll() = writes.withLock {
        deleteOldMemory()
        for (key in listOf(SettingKeys.ROUTINES, SettingKeys.ROUTINE_SIGNATURES, SettingKeys.FOUND_CONTACTS)) {
            reset(key)
        }
    }

    private suspend fun <T> reset(key: SettingKey<T>) = settings.set(key, key.default)

    /**
     * One change of the routines under the store's one lock, so that no other change of the memory runs between its read
     * and its write (review I3 of plan 8C's Task 12): [update] gets them as they are and returns them as they should be,
     * with a result. They are written only when they changed; when [update] throws, nothing changes. They are written as
     * [update] gives them, so it keeps the store's rule itself: one routine per name by [sameKey]. [update] may suspend,
     * so that the debug canaries run their store's transaction inside it (review C2 of plan 8E's Task 11); it must never
     * call this store again, whose lock it holds.
     */
    suspend fun <T> changeEntries(update: suspend (MemoryEntries) -> Pair<MemoryEntries, T>): T = writes.withLock {
        val now = readEntries()
        val (next, result) = update(now)
        if (next.routines != now.routines) settings.set(SettingKeys.ROUTINES, next.routines)
        result
    }

    /** The routines as one value, read under the store's lock. */
    suspend fun entries(): MemoryEntries = writes.withLock { readEntries() }

    private suspend fun readEntries() = MemoryEntries(settings.get(SettingKeys.ROUTINES))

    private suspend fun <T> change(key: SettingKey<T>, update: (T) -> T) = writes.withLock { settings.set(key, update(settings.get(key))) }

    override fun toString(): String = "SettingsMemoryStore"

    companion object {
        const val MAX_FOUND = 20

        /** The one rule by which the memory takes two names of routines for the same: after `Normalizer`. */
        fun sameKey(a: String, b: String): Boolean = Normalizer.normalize(a) == Normalizer.normalize(b)
    }
}

/** The routines, as the value of [SettingsMemoryStore.changeEntries]. toString prints only counts. */
internal data class MemoryEntries(val routines: List<Routine>) {
    override fun toString(): String = "MemoryEntries(routines=${routines.size})"
}
