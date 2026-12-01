package dev.kestrel.privacy

import android.content.Context
import androidx.room.Room
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.serializer
import java.io.File

/**
 * An evaluation session's own storage (main spec 22.9.1; plan 8C), in debug builds only: the database file
 * `eval-<session>.db` in Kestrel's own databases folder, with Kestrel's schema, whose settings table and store of
 * customizations are the session's, each under a key of its own, as the owner's are (spec 22.3.2): the settings under
 * `kestrel.eval.<session>.settings`, which only the close erases, and the store under `kestrel.eval.<session>.customizations`,
 * the erasable key that the store's writes guard and its "Delete all customizations" erases, so that neither the store's
 * first write in a process nor its deletion touches the session's settings (its safety overrides and its memory). Nothing
 * of the owner's is in it, and nothing of it is the owner's. [close] ends it in order, each step idempotent: it marks the
 * session closing, closes and deletes the file, and erases both keys; a close that stops part-way is finished at the next
 * start ([sessions] lists a closing session, and [eraseOrphanKeys] erases the keys whose file is gone). A second [close]
 * does nothing, and after the close every use of the session's storage fails with an [IllegalStateException], so that
 * nothing opens its file or makes its keys again; take [settings] and [customizations] from the session at each use, and
 * keep neither past its close.
 */
class SessionStore private constructor(private val context: Context, val session: String) {
    private val settingsKey = KeystoreErasableKey.of(KeystoreKeys.evaluationSettingsKey(session))
    private val storeKey = KeystoreErasableKey.of(KeystoreKeys.evaluationStoreKey(session))
    private val database = KestrelDatabase.build(Room.databaseBuilder(context.applicationContext, KestrelDatabase::class.java, fileName(session)))

    private val settingsStore = SettingsStore(database.settingsDao(), AesGcmFieldCipher { settingsKey.get() })
    private val customizationStore = CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), storeKey)

    // Serializes the close; [closed] is read without the lock by every use, and [ended] says that every step of the close
    // ran, so that a close that stopped part-way runs its later steps again, each idempotent, and a finished one does nothing.
    private val lifecycle = Mutex()

    @Volatile
    private var closed = false
    private var ended = false

    val settings: SettingsStore
        get() = whileOpen(settingsStore)

    val customizations: CustomizationArchiveStore
        get() = whileOpen(customizationStore)

    /** Whether a close of this session started (main spec 22.9.1: a cleanup ended part-way is finished at the next start). */
    suspend fun closing(): Boolean = settings.get(CLOSING)

    suspend fun markClosing() = settings.set(CLOSING, true)

    /** Ends the session: marks it closing, closes and deletes its file, then erases its two keys. A second close does nothing. */
    suspend fun close() = lifecycle.withLock {
        if (ended) return@withLock
        if (!closed) {
            markClosing()
            closed = true
        }
        database.close()
        context.deleteDatabase(fileName(session))
        File("${context.getDatabasePath(fileName(session)).path}.lck").delete()
        storeKey.erase()
        settingsKey.erase()
        ended = true
    }

    private fun <T> whileOpen(store: T): T {
        check(!closed) { "This evaluation session's storage is closed" }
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
