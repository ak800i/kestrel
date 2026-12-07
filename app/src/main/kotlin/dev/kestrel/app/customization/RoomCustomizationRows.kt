package dev.kestrel.app.customization

import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.store.CandidateRow
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.ItemHead
import dev.kestrel.customization.store.ItemRow
import dev.kestrel.customization.store.RevisionHead
import dev.kestrel.customization.store.RevisionRow
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.privacy.crypto.KeyErasure
import dev.kestrel.privacy.customizations.CustomizationArchive
import dev.kestrel.privacy.customizations.PlainCandidate
import dev.kestrel.privacy.customizations.PlainItem
import dev.kestrel.privacy.customizations.PlainRevision
import dev.kestrel.privacy.customizations.PlainUsage

/**
 * The store's rows in `:core:privacy`'s encrypted tables (main spec 22.3.2 and 22.10; plan 8C): the owner's under
 * kestrel.customizations, or an evaluation session's in its own database. Each call is one transaction of [archive];
 * [converting] and [deleteAll] hold the same database's settings in it, through the old memory's keys
 * ([SettingsLegacyMemory], plan 8E).
 */
internal class RoomCustomizationRows(private val archive: CustomizationArchive) : CustomizationRows {
    override suspend fun <T> read(block: (CustomizationTables) -> T): T = archive.read { block(Tables(it)) }

    override suspend fun <T> write(block: (CustomizationTables) -> T): T = archive.write { block(Tables(it)) }

    override suspend fun <T> converting(block: (CustomizationTables, LegacyMemory) -> T): T =
        archive.writeWithSettings { plain, settings -> block(Tables(plain), SettingsLegacyMemory(settings)) }

    override suspend fun deleteAll(old: (LegacyMemory) -> Unit): Boolean =
        archive.deleteAll { settings -> old(SettingsLegacyMemory(settings)) } == KeyErasure.ERASED

    private class Tables(private val plain: CustomizationArchive.Tables) : CustomizationTables {
        override fun items(): List<ItemRow> = plain.items().map(::item)

        override fun items(state: String): List<ItemRow> = plain.items(state).map(::item)

        override fun itemHeads(): List<ItemHead> = plain.itemHeads().map { ItemHead(it.id, it.kind, it.state, it.changedMillis) }

        override fun item(id: String): ItemRow? = plain.item(id)?.let(::item)

        override fun putItem(row: ItemRow) = plain.putItem(PlainItem(row.id, row.kind, row.state, row.changedMillis, row.payload))

        override fun deleteItem(id: String) = plain.deleteItem(id)

        override fun revisionHeads(): List<RevisionHead> = plain.revisionHeads().map { RevisionHead(it.id, it.itemId, it.createdMillis) }

        override fun revision(id: String): RevisionRow? = plain.revision(id)?.let(::revision)

        override fun putRevision(row: RevisionRow) = plain.insertRevision(PlainRevision(row.id, row.item, row.createdMillis, row.payload))

        override fun deleteRevision(id: String) = plain.deleteRevision(id)

        override fun candidates(): List<CandidateRow> = plain.candidates().map(::candidate)

        override fun candidate(id: String): CandidateRow? = plain.candidate(id)?.let(::candidate)

        override fun putCandidate(row: CandidateRow) =
            plain.insertCandidate(PlainCandidate(row.id, row.item, row.importId, row.createdMillis, row.payload))

        override fun deleteCandidate(id: String) = plain.deleteCandidate(id)

        override fun usage(id: String): UsageRow? = plain.usage(id)?.let { UsageRow(it.id, it.payload) }

        override fun usages(): List<UsageRow> = plain.usages().map { UsageRow(it.id, it.payload) }

        override fun putUsage(row: UsageRow) = plain.putUsage(PlainUsage(row.id, row.payload))

        override fun deleteUsage(id: String) = plain.deleteUsage(id)

        private fun item(row: PlainItem) = ItemRow(row.id, row.kind, row.state, row.changedMillis, row.payload)

        private fun revision(row: PlainRevision) = RevisionRow(row.id, row.item, row.createdMillis, row.payload)

        private fun candidate(row: PlainCandidate) = CandidateRow(row.id, row.item, row.importId, row.createdMillis, row.payload)
    }

    override fun toString(): String = "RoomCustomizationRows"
}
