package dev.kestrel.app.customization

import dev.kestrel.agent.port.RecentContacts
import dev.kestrel.app.SettingKeys
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The names of the contacts that recent tasks found, in one context's [settings] (D32 item 44 of sub-project 5; plan 8F,
 * "Changes to the design" 11 and 12): at most [MAX], newest first, one per name by [Normalizer], so "Ana" replaces "ana".
 * The recogniser's boost words read them ([names]). They are history, not customizations: "Delete history" deletes them,
 * and only once the history went ([deletingHistory]). One writer at a time.
 */
internal class RecentContactsStore(private val settings: SettingsStore) : RecentContacts {
    private val writes = Mutex()

    override suspend fun add(names: List<String>) = writes.withLock {
        val kept = settings.get(SettingKeys.FOUND_CONTACTS)
        settings.set(SettingKeys.FOUND_CONTACTS, (names.reversed() + kept).distinctBy(Normalizer::normalize).take(MAX))
    }

    /** The names, newest first. */
    suspend fun names(): List<String> = settings.get(SettingKeys.FOUND_CONTACTS)

    suspend fun clear() = writes.withLock { settings.set(SettingKeys.FOUND_CONTACTS, SettingKeys.FOUND_CONTACTS.default) }

    /**
     * "Delete history" (spec 13.5 and D17; plan 8F): [deleteHistory], the deletion of the logs and the past conversations,
     * which throws only when it deleted nothing, and then the names, so that they go with the history and stay when its
     * deletion fails or is cancelled. Once the history went, a failure of the names' deletion goes to [report] by its class
     * and is not thrown: the history is gone, and the next "Delete history" takes the names.
     */
    suspend fun <T> deletingHistory(report: (String, Throwable) -> Unit, deleteHistory: suspend () -> T): T = deleteHistory().also {
        try {
            clear()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(CLEARING, e)
        }
    }

    override fun toString(): String = "RecentContactsStore"

    companion object {
        const val MAX = 20

        /** What [deletingHistory] names when the names' deletion failed after the history's. */
        const val CLEARING = "Deleting the contacts that recent tasks found"
    }
}
