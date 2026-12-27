package dev.kestrel.app.conversation

import dev.kestrel.app.customization.RecentContactsStore
import dev.kestrel.privacy.conversations.ConversationArchiveStore
import dev.kestrel.privacy.crypto.KeyErasure
import kotlinx.coroutines.CancellationException

/**
 * "Delete history" as the conversations' archive runs it (design 9.7 of sub-project 7; spec 13.5 and D17; plan 8F):
 * [deleteStored], PrivacyStore's deletion of both logs with the conversations and their index, which throws only when
 * it deleted nothing, and then what else is history: the outcome's notification, whose tap would open a deleted conversation
 * ([forgetOutcome]), and the [foundContacts], so that they go with the history and stay when its deletion fails or is
 * cancelled. Once the history went, a failure of the names' deletion goes to [report] by its class and is not thrown: the
 * history is gone, and the next "Delete history" takes the names.
 */
internal class OwnerHistory(
    private val deleteStored: suspend () -> KeyErasure,
    private val foundContacts: RecentContactsStore,
    private val forgetOutcome: () -> Unit,
    private val report: (String, Throwable) -> Unit,
) {
    suspend fun delete(): KeyErasure = deleteStored().also {
        forgetOutcome()
        try {
            foundContacts.clear()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(CLEARING_CONTACTS, e)
        }
    }

    companion object {
        /** What [delete] names when the found contacts' deletion failed after the history's. */
        const val CLEARING_CONTACTS = "Deleting the contacts that recent tasks found"

        /**
         * The archive of conversations on [table] whose "Delete history" is [deleteStored] and then [forgetOutcome] and the
         * [foundContacts]' deletion: AppGraph's on the owner's tables, and a device test's on tables of its own, because
         * running it on the owner's would delete his past conversations.
         */
        fun archive(
            table: ConversationArchiveStore,
            deleteStored: suspend () -> KeyErasure,
            foundContacts: RecentContactsStore,
            forgetOutcome: () -> Unit,
            report: (String, Throwable) -> Unit,
        ): RoomRecordArchive = RoomRecordArchive(table, OwnerHistory(deleteStored, foundContacts, forgetOutcome, report)::delete)
    }
}
