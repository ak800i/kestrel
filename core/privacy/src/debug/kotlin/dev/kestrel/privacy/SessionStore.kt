package dev.kestrel.privacy

import android.content.Context
import androidx.room.Room
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeyErasure
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.customizations.CustomizationArchive
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.db.SettingsDao
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.SettingsTables
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * An evaluation session's own storage (main spec 22.9.1; plan 8C), in debug builds only: the database file
 * `eval-<session>.db` in Kestrel's own databases folder, with Kestrel's schema, whose settings table and store of
 * customizations are the session's, each under a key of its own, as the owner's are (spec 22.3.2): the settings under
 * `kestrel.eval.<session>.settings`, which only the close erases, and the store under `kestrel.eval.<session>.customizations`,
 * the erasable key that the store's writes guard and its "Delete all customizations" erases, so that neither the store's
 * first write in a process nor its deletion touches the session's settings (its safety overrides and its memory). Nothing
 * of the owner's is in it, and nothing of it is the owner's. [close] ends it in order, each step idempotent: it marks the
 * session closing, closes the session's [SessionGate], which waits for the uses in flight, closes and deletes the file,
 * and erases both keys; a close that stops part-way is finished at the next start ([sessions] lists a closing session,
 * and [eraseOrphanKeys] erases the keys whose file is gone). A second [close] does nothing.
 *
 * Every use of the database and of the keys goes through the gate: the settings' table and their key, and each call of
 * the store of customizations. So [settings] and [customizations] may be kept, as a round keeps its space: once the close
 * started, each of their uses fails with an [IllegalStateException] before it touches the file or a key, and nothing
 * opens the file or makes a key again (review I1 of plan 8C's Task 12).
 */
class SessionStore private constructor(private val context: Context, val session: String) {
    private val settingsKey = KeystoreErasableKey.of(KeystoreKeys.evaluationSettingsKey(session))
    private val storeKey = KeystoreErasableKey.of(KeystoreKeys.evaluationStoreKey(session))
    private val database = KestrelDatabase.build(Room.databaseBuilder(context.applicationContext, KestrelDatabase::class.java, fileName(session)))
    private val gate = SessionGate()

    private val settingsStore = SettingsStore(GatedSettingsDao(database.settingsDao(), gate), AesGcmFieldCipher { gate.using { settingsKey.get() } })
    private val customizationStore = GatedArchive(
        CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), storeKey, settingsStore),
        gate,
    )

    // Serializes the close; [ended] says that every step of the close ran, so that a close that stopped part-way runs its
    // later steps again, each idempotent, and a finished one does nothing.
    private val lifecycle = Mutex()
    private var ended = false

    val settings: SettingsStore
        get() = whileOpen(settingsStore)

    val customizations: CustomizationArchive
        get() = whileOpen(customizationStore)

    /** Whether a close of this session started (main spec 22.9.1: a cleanup ended part-way is finished at the next start). */
    suspend fun closing(): Boolean = settings.get(CLOSING)

    suspend fun markClosing() = settings.set(CLOSING, true)

    /**
     * Ends the session: marks it closing, refuses every later use and waits for those in flight, closes and deletes its
     * file, then erases its two keys. A second close does nothing.
     */
    suspend fun close() = lifecycle.withLock {
        if (ended) return@withLock
        if (!gate.closed) {
            markClosing()
            withContext(Dispatchers.IO) { gate.close() }
        }
        database.close()
        context.deleteDatabase(fileName(session))
        File("${context.getDatabasePath(fileName(session)).path}.lck").delete()
        storeKey.erase()
        settingsKey.erase()
        ended = true
    }

    /**
     * Lets this instance go without ending the session, as the process's end does: it refuses every later use and waits
     * for those in flight, and closes the database; the file, its mark and the keys stay for the instance that the next
     * [open] makes. A later [close] of this instance does nothing. The device tests' restart runs it before a new registry
     * opens the same file, so that no two databases are open on it.
     */
    suspend fun release() = lifecycle.withLock {
        if (ended) return@withLock
        withContext(Dispatchers.IO) { gate.close() }
        database.close()
        ended = true
    }

    private fun <T> whileOpen(store: T): T {
        gate.ensureOpen()
        return store
    }

    override fun toString(): String = "SessionStore(session=$session)"

    companion object {
        private const val PREFIX = "eval-"
        private const val SUFFIX = ".db"
        private val CLOSING = SettingKey("evaluation-closing", Boolean.serializer(), false)

        fun fileName(session: String): String = "$PREFIX$session$SUFFIX"

        /** Opens session [session]'s storage, which a new session's first write makes. */
        fun open(context: Context, session: String): SessionStore {
            require(KestrelSessions.valid(session)) { "A session's id is 16 to 32 lower-case letters and digits" }
            return SessionStore(context.applicationContext, session)
        }

        /** The sessions whose files exist. */
        fun sessions(context: Context): List<String> =
            context.databaseList().filter { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }
                .map { it.removePrefix(PREFIX).removeSuffix(SUFFIX) }.filter(KestrelSessions::valid).sorted()

        /** Erases both keys of every session whose file is gone, which a close that stopped before its last step left. */
        fun eraseOrphanKeys(context: Context): Int {
            val open = sessions(context).toSet()
            val orphans = KeystoreKeys.aliases(KeystoreKeys.EVALUATION_PREFIX).filter { KeystoreKeys.evaluationSessionOf(it) !in open }
            orphans.forEach { KeystoreErasableKey.of(it).erase() }
            return orphans.size
        }
    }
}

/** A session's id (main spec 22.9.1): it names a file and a key, so it holds no path's characters. */
internal object KestrelSessions {
    private val SESSION = Regex("[a-z0-9]{16,32}")

    fun valid(session: String): Boolean = SESSION.matches(session)
}

/**
 * The guard of one evaluation session's storage (review I1 of plan 8C's Task 12): every use of the session's database
 * and keys runs inside [using], and [close] refuses every later use and waits until the uses in flight have ended, so
 * that no use runs while the close deletes the file and erases the keys, and none starts after it. A use that starts
 * another use inside it (a transaction that reads its key) counts twice. toString prints only the state.
 */
internal class SessionGate {
    private val lock = ReentrantLock()
    private val idle = lock.newCondition()
    private var inUse = 0

    @Volatile
    var closed = false
        private set

    fun ensureOpen() = check(!closed) { "This evaluation session's storage is closed" }

    fun enter() = lock.withLock {
        ensureOpen()
        inUse++
    }

    fun exit() = lock.withLock {
        inUse--
        if (inUse == 0) idle.signalAll()
    }

    inline fun <T> using(block: () -> T): T {
        enter()
        try {
            return block()
        } finally {
            exit()
        }
    }

    /** Refuses every later use, and blocks until no use is in flight. */
    fun close() = lock.withLock {
        closed = true
        while (inUse > 0) idle.await()
    }

    override fun toString(): String = "SessionGate(closed=$closed)"
}

// The session's settings table behind its gate: each call, and each value that an observation reads, checks it.
private class GatedSettingsDao(private val dao: SettingsDao, private val gate: SessionGate) : SettingsDao {
    override suspend fun get(name: String): SettingRow? = gate.using { dao.get(name) }

    override fun observe(name: String): Flow<SettingRow?> = flow {
        gate.ensureOpen()
        emitAll(dao.observe(name).onEach { gate.ensureOpen() })
    }

    override suspend fun put(row: SettingRow) = gate.using { dao.put(row) }

    override suspend fun delete(name: String): Int = gate.using { dao.delete(name) }

    override fun getNow(name: String): SettingRow? = gate.using { dao.getNow(name) }

    override fun putNow(row: SettingRow) = gate.using { dao.putNow(row) }

    override fun deleteNow(name: String): Int = gate.using { dao.deleteNow(name) }
}

// The session's store of customizations behind its gate: each call is one use, its transaction and its key inside it.
private class GatedArchive(private val archive: CustomizationArchive, private val gate: SessionGate) : CustomizationArchive {
    override suspend fun <T> read(block: (CustomizationArchive.Tables) -> T): T = gate.using { archive.read(block) }

    override suspend fun <T> write(block: (CustomizationArchive.Tables) -> T): T = gate.using { archive.write(block) }

    override suspend fun <T> writeWithSettings(block: (CustomizationArchive.Tables, SettingsTables) -> T): T =
        gate.using { archive.writeWithSettings(block) }

    override suspend fun deleteAll(alsoInSettings: (SettingsTables) -> Unit): KeyErasure = gate.using { archive.deleteAll(alsoInSettings) }

    override fun toString(): String = "GatedArchive($gate)"
}
