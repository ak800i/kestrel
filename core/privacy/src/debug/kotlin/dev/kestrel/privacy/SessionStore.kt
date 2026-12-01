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
 * start ([sessions] lists a closing session, and [eraseOrphanKeys] erases the keys whose file is gone).
 */
class SessionStore private constructor(private val context: Context, val session: String) {
    private val settingsKey = KeystoreErasableKey.of(KeystoreKeys.evaluationSettingsKey(session))
    private val storeKey = KeystoreErasableKey.of(KeystoreKeys.evaluationStoreKey(session))
    private val database = KestrelDatabase.build(Room.databaseBuilder(context.applicationContext, KestrelDatabase::class.java, fileName(session)))

    val settings = SettingsStore(database.settingsDao(), AesGcmFieldCipher { settingsKey.get() })

    val customizations = CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), storeKey)

    /** Whether a close of this session started (main spec 22.9.1: a cleanup ended part-way is finished at the next start). */
    suspend fun closing(): Boolean = settings.get(CLOSING)

    suspend fun markClosing() = settings.set(CLOSING, true)

    /** Ends the session: marks it closing, closes and deletes its file, then erases its two keys. */
    suspend fun close() {
        markClosing()
        database.close()
        context.deleteDatabase(fileName(session))
        File("${context.getDatabasePath(fileName(session)).path}.lck").delete()
        storeKey.erase()
        settingsKey.erase()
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
