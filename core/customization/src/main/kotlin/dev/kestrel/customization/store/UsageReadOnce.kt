package dev.kestrel.customization.store

import dev.kestrel.customization.conversion.LegacyMemory

/**
 * The store's rows with the usage rows of each transaction read from [rows] at most once (plan cln-99). The store finds a
 * line's or an item's usage row only by its payload ([UseRows]), so each list of the usage rows decrypts every row; in
 * one transaction, a deletion that drops its items' rows after a check of their usage, and "Approve all", whose every
 * commit follows its units' rows, would otherwise read them all again for each step. The first list keeps the rows for
 * the rest of the transaction, the transaction's puts and deletions keep them equal to the table, and every later read
 * of a usage row answers from them. Every transaction that the store's code runs goes through it ([of]).
 */
internal class UsageReadOnce private constructor(private val rows: CustomizationRows) : CustomizationRows {
    override suspend fun <T> read(block: (CustomizationTables) -> T): T = rows.read { block(Tables(it)) }

    override suspend fun <T> write(block: (CustomizationTables) -> T): T = rows.write { block(Tables(it)) }

    override suspend fun <T> converting(block: (CustomizationTables, LegacyMemory) -> T): T = rows.converting { tables, legacy -> block(Tables(tables), legacy) }

    override suspend fun deleteAll(old: (LegacyMemory) -> Unit): Boolean = rows.deleteAll(old)

    override fun toString(): String = "UsageReadOnce($rows)"

    // One transaction's tables: [listed] is null until the first list of the usage rows, and then holds them in its order.
    private class Tables(private val tables: CustomizationTables) : CustomizationTables by tables {
        private var listed: LinkedHashMap<String, UsageRow>? = null

        override fun usages(): List<UsageRow> = (listed ?: tables.usages().associateByTo(LinkedHashMap()) { it.id }.also { listed = it }).values.toList()

        override fun usage(id: String): UsageRow? = listed.let { if (it == null) tables.usage(id) else it[id] }

        override fun putUsage(row: UsageRow) {
            tables.putUsage(row)
            listed?.put(row.id, row)
        }

        override fun deleteUsage(id: String) {
            tables.deleteUsage(id)
            listed?.remove(id)
        }
    }

    companion object {
        /** [rows], each of whose transactions reads the usage rows at most once. */
        fun of(rows: CustomizationRows): CustomizationRows = rows as? UsageReadOnce ?: UsageReadOnce(rows)
    }
}
