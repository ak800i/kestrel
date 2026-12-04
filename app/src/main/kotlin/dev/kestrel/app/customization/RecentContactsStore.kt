package dev.kestrel.app.customization

import dev.kestrel.agent.port.RecentContacts
import dev.kestrel.app.SettingKeys
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The names of the contacts that recent tasks found, in one context's [settings] (D32 item 44 of sub-project 5; plan 8F,
 * "Changes to the design" 11 and 12): at most [MAX], newest first, one per name by [Normalizer], so "Ana" replaces "ana".
 * The recogniser's boost words read them ([names]). They are history, not customizations: "Delete history" deletes them,
 * and only once the history went ([dev.kestrel.app.conversation.OwnerHistory]). One writer at a time.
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

    override fun toString(): String = "RecentContactsStore"

    companion object {
        const val MAX = 20
    }
}
