package dev.kestrel.privacy

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import dev.kestrel.privacy.conversations.ConversationArchiveStore
import dev.kestrel.privacy.conversations.TurnEventArchiveStore
import dev.kestrel.privacy.credentials.CredentialStore
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.customizations.TransactionRunner
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeyErasure
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogStore
import dev.kestrel.privacy.settings.SettingsStore
import java.util.concurrent.Callable

/**
 * Kestrel's encrypted storage: the activity log, the network log, the settings, the providers' credentials, the past
 * conversations, the transcript's events (plan 8A) and the store of customizations (plan 8C) (design spec, sections 10.7
 * and 13.4; design 9 of sub-project 7). App code should get the stores from `KestrelApplication.graph` instead of creating
 * another `PrivacyStore`.
 *
 * Its stores live in [database], the process's [KestrelDatabase.get]. The constructor that takes a database is this
 * module's, for a device test that must not share the process's database with other tests (plan 8C). The Keystore's keys
 * belong to the process, not to a database, and an erasable key's object assumes that one database holds everything
 * under it: so a store on another database may read the erasable stores (the conversations, the transcript and the
 * customizations) but must never write or delete them, which could erase the key of the process's database's rows.
 */
class PrivacyStore internal constructor(context: Context, private val database: KestrelDatabase, clock: () -> Long = System::currentTimeMillis) {
    /** Kestrel's storage in the process's database ([KestrelDatabase.get]). */
    constructor(context: Context, clock: () -> Long = System::currentTimeMillis) : this(context, KestrelDatabase.get(context), clock)

    private val dataKey by lazy { KeystoreKeys.getOrCreate(KeystoreKeys.DATA_KEY) }
    private val cipher = AesGcmFieldCipher { dataKey }
    private val strongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
    private val credentialsKey by lazy { KeystoreKeys.getOrCreate(KeystoreKeys.CREDENTIALS_KEY, strongBox) }

    val logs = LogStore(database.logDao(), cipher, clock, order = database.historyOrder)
    val settings = SettingsStore(
        database.settingsDao(),
        cipher,
        onUnreadable = { name ->
            logs.append(ActivityEvent(ActivityKind.ERROR, "The setting '$name' could not be read, so Kestrel uses its default"))
        },
    )

    /**
     * The providers' credentials, under their own key, in StrongBox when the device has it (design spec, section 10.7). A
     * credential that cannot be read is reported only to Android's log, without its ID, and never to the activity log; its
     * profile then asks the owner to sign in again.
     */
    val credentials = CredentialStore(
        database.credentialsDao(),
        AesGcmFieldCipher { credentialsKey },
        onUnreadable = { Log.w(TAG, "A stored credential could not be read") },
    )

    /**
     * The past conversations, under their own key, which "delete history" erases with the rows, so that no copy of the
     * database file can be read afterwards (design 9.1 and 9.7 of sub-project 7). A conversation in a format that this
     * version cannot read is kept and reported to the activity log by its kind only, never by its id or its words; one that
     * fails its check is deleted and reported by plan 7B's store, which the app graph wires (design 9.2).
     */
    val conversations = ConversationArchiveStore(
        database.conversationDao(),
        KeystoreErasableKey.of(KeystoreKeys.CONVERSATIONS_KEY),
        onUnknownFormat = {
            logs.append(ActivityEvent(ActivityKind.ERROR, "A past conversation is in a format that this version of Kestrel cannot read, so Kestrel keeps it"))
        },
    )

    /**
     * The transcript's events (spec 22.2.3; plan 8A), under the conversations' key and its one object, so that both stores
     * share its guard. Each conversation's events go with it, also in "delete history", by the table's foreign key.
     */
    val transcript = TurnEventArchiveStore(
        database.turnEventDao(),
        KeystoreErasableKey.of(KeystoreKeys.CONVERSATIONS_KEY),
        nothingStored = database.conversationDao()::isEmpty,
    )

    /**
     * The store of customizations (main spec 22.3.2; plan 8C), under its own key, which "Delete all customizations"
     * erases with the rows. "Delete history" never touches it, because customizations are memory, not history.
     */
    val customizations = CustomizationArchiveStore(
        database.customizationDao(),
        transactionsOf(database),
        KeystoreErasableKey.of(KeystoreKeys.CUSTOMIZATIONS_KEY),
        settings,
    )

    /**
     * "Delete history" (design spec, section 13.5; design 9.7 of sub-project 7): deletes both logs, every conversation,
     * the open one too, with the transcript's events, which the table's foreign key takes with their conversations (plan
     * 8A), and the index of past conversations in one transaction of the one database, and then erases the
     * conversations' key. It takes its turn among the logs' appends ([LogStore.inOrder]), so that an entry whose append
     * asked before it is deleted with the history and one that asks later stays. It throws only when the transaction
     * did not commit, which deletes nothing; once it has committed, it returns whether the key went ([KeyErasure.KEPT]
     * when it could not be erased, which the archive's next change erases before it stores anything).
     */
    suspend fun deleteHistory(): KeyErasure = logs.inOrder { conversations.deleteAll(alsoDeleting = database.logDao()::deleteEveryEntry) }

    companion object {
        private const val TAG = "Kestrel"

        /** [database]'s transactions, for a store whose calls are each one transaction. */
        fun transactionsOf(database: KestrelDatabase): TransactionRunner = object : TransactionRunner {
            override fun <T> run(block: () -> T): T = database.runInTransaction(Callable { block() })
        }
    }
}
