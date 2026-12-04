package dev.kestrel.app.agent

import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.port.MemoryStore
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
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
 *
 * The routines and their signature counts wait in 1.1.0's keys ([LegacyKeys]) for their conversion (plan 8F), so every
 * read of them is strict ([SettingsStore.read]), never `SettingsStore.get`, which deletes a row that fails its check: a
 * row that cannot be read is no routine and no count to match or to offer by, is never written, and stays byte for byte
 * for the conversion. Each meeting of one is reported by its class to [report]; a save or a count into it fails with
 * [UnreadableSettingException] and changes nothing.
 */
internal class SettingsMemoryStore(
    private val settings: SettingsStore,
    private val deleteOldMemory: suspend () -> Unit,
    private val approved: suspend (packageName: String, providerId: String) -> Boolean,
    private val approve: suspend (packageName: String, providerId: String) -> Unit,
    private val report: (String, Throwable) -> Unit,
) : MemoryStore {
    private val writes = Mutex()

    override suspend fun addFoundContacts(names: List<String>) = writes.withLock {
        val found = settings.get(SettingKeys.FOUND_CONTACTS)
        settings.set(SettingKeys.FOUND_CONTACTS, (names.reversed() + found).distinctBy { Normalizer.normalize(it) }.take(MAX_FOUND))
    }

    override suspend fun screenshotApproved(packageName: String, providerId: String): Boolean = approved(packageName, providerId)

    override suspend fun approveScreenshots(packageName: String, providerId: String) = approve(packageName, providerId)

    override suspend fun routines(): List<Routine> = readable(LegacyKeys.ROUTINES, READING_ROUTINES) ?: emptyList()

    override suspend fun saveRoutine(routine: Routine) =
        change(LegacyKeys.ROUTINES, SAVING_ROUTINE) { routines -> routines.filterNot { sameKey(it.name, routine.name) } + routine }

    override suspend fun countSignature(signature: String): Int {
        var count = 0
        change(LegacyKeys.SIGNATURES, COUNTING_SIGNATURE) { counts ->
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
    suspend fun replaceRoutine(oldName: String, routine: Routine) = change(LegacyKeys.ROUTINES, SAVING_ROUTINE) { routines ->
        val stored = routines.firstOrNull { sameKey(it.name, oldName) }
        val edited = stored?.copy(name = routine.name, phrasings = routine.phrasings) ?: routine
        val kept = routines.filter { it === stored || (!sameKey(it.name, oldName) && !sameKey(it.name, routine.name)) }
        if (stored != null) kept.map { if (it === stored) edited else it } else kept + edited
    }

    suspend fun deleteRoutine(name: String): Boolean {
        var found = false
        change(LegacyKeys.ROUTINES, SAVING_ROUTINE) { routines -> routines.filterNot { sameKey(it.name, name) }.also { found = it.size < routines.size } }
        return found
    }

    suspend fun signatures(): Map<String, Int> = readable(LegacyKeys.SIGNATURES, READING_SIGNATURES) ?: emptyMap()

    suspend fun foundContacts(): List<String> = settings.get(SettingKeys.FOUND_CONTACTS)

    /**
     * "Delete all memory" (spec 5.1 goal 4; design D22): 1.1.0's facts, aliases, route notes, routines and signature
     * counts that no conversion moved yet, also a key that cannot be read, in one transaction that marks their domains, so
     * that no later conversion brings them back (Task 13's review of plan 8E; plan 8F); then the found contacts.
     */
    suspend fun deleteAll() = writes.withLock {
        deleteOldMemory()
        settings.set(SettingKeys.FOUND_CONTACTS, SettingKeys.FOUND_CONTACTS.default)
    }

    /**
     * One change of the routines under the store's one lock, so that no other change of the memory runs between its read
     * and its write (review I3 of plan 8C's Task 12): [update] gets them as a strict read found them and returns them as
     * they should be, with a result. They are written only when they changed; when [update] throws, nothing changes. They
     * are written as [update] gives them, so it keeps the store's rule itself: one routine per name by [sameKey]. [update]
     * may suspend, so that the debug canaries run their store's transaction inside it (review C2 of plan 8E's Task 11); it
     * must never call this store again, whose lock it holds. A routines row that cannot be read is not given to [update]:
     * the change throws [UnreadableSettingException] before it, and the row stays byte for byte (plan 8F).
     */
    suspend fun <T> changeEntries(update: suspend (MemoryEntries) -> Pair<MemoryEntries, T>): T = writes.withLock {
        val now = MemoryEntries(strict(LegacyKeys.ROUTINES))
        val (next, result) = update(now)
        if (next.routines != now.routines) settings.set(LegacyKeys.ROUTINES, next.routines)
        result
    }

    /** The routines as one value, read strictly under the store's lock; throws [UnreadableSettingException] when their row cannot be read. */
    suspend fun entries(): MemoryEntries = writes.withLock { MemoryEntries(strict(LegacyKeys.ROUTINES)) }

    // [key]'s value by a strict read, or null when its row cannot be read, which is reported as [what] and stays.
    private suspend fun <T> readable(key: SettingKey<T>, what: String): T? = try {
        strict(key)
    } catch (e: UnreadableSettingException) {
        report(what, e)
        null
    }

    // [key]'s value by a strict read: its default when absent; a row that cannot be read throws, and stays as it is.
    private suspend fun <T> strict(key: SettingKey<T>): T = when (val read = settings.read(key)) {
        StoredSetting.Absent -> key.default
        is StoredSetting.Value -> read.value
        is StoredSetting.Unreadable -> throw UnreadableSettingException(key.name, read.reason)
    }

    // One change of [key] under the lock by a strict read; a row that cannot be read is reported as [what], and the change
    // throws and writes nothing.
    private suspend fun <T> change(key: SettingKey<T>, what: String, update: (T) -> T) = writes.withLock {
        val now = try {
            strict(key)
        } catch (e: UnreadableSettingException) {
            report(what, e)
            throw e
        }
        settings.set(key, update(now))
    }

    override fun toString(): String = "SettingsMemoryStore"

    companion object {
        const val MAX_FOUND = 20

        // The fixed descriptions of what met a row that cannot be read, which the report logs before the error's class.
        private const val READING_ROUTINES = "Reading the saved routines"
        private const val READING_SIGNATURES = "Reading the routines' signature counts"
        private const val SAVING_ROUTINE = "Changing the saved routines"
        private const val COUNTING_SIGNATURE = "Counting a routine's signature"

        /** The one rule by which the memory takes two names of routines for the same: after `Normalizer`. */
        fun sameKey(a: String, b: String): Boolean = Normalizer.normalize(a) == Normalizer.normalize(b)
    }
}

/** The routines, as the value of [SettingsMemoryStore.changeEntries]. toString prints only counts. */
internal data class MemoryEntries(val routines: List<Routine>) {
    override fun toString(): String = "MemoryEntries(routines=${routines.size})"
}

/**
 * A setting that a strict read could not read (plan 8F): its key's fixed name and why, never its value. The row stays as
 * it is, so that a later version or the conversion may read it.
 */
internal class UnreadableSettingException(val setting: String, val reason: StoredSetting.Reason) :
    IllegalStateException("The setting $setting cannot be read: $reason")
