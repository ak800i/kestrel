package dev.kestrel.customization.store

/**
 * The usage rows of a store's transaction (spec 22.3.2, 22.8.2 and 22.8.3; plans 8E and 8H): each line's [EntryUsage] and
 * each whole item's [ItemUsage], found among the usage rows by their payloads, each by its random id, the unit's stable
 * id; the lines' rows kept for each line that a new revision still holds ([carry]); both kinds gone with their item
 * ([dropItem]); and the count of verified tasks in its fixed row ([UsageIds.VERIFIED_TASKS]).
 */
object UseRows {
    /** Every line's usage row, by its id. */
    fun entries(tables: CustomizationTables): Map<String, EntryUsage> = rows(tables, RowCodec::entry)

    /** Every whole item's usage row, by its id. */
    fun items(tables: CustomizationTables): Map<String, ItemUsage> = rows(tables, RowCodec::itemUsage)

    fun putEntry(tables: CustomizationTables, id: String, usage: EntryUsage) = tables.putUsage(UsageRow(id, RowCodec.entryPayload(usage)))

    fun putItem(tables: CustomizationTables, id: String, usage: ItemUsage) = tables.putUsage(UsageRow(id, RowCodec.itemUsagePayload(usage)))

    /** The usage row of the item [item], by its id; null when the item has none. */
    fun itemRow(tables: CustomizationTables, item: String): Pair<String, ItemUsage>? = items(tables).entries.firstOrNull { it.value.of == item }?.toPair()

    /** The fingerprint of a line as a file holds it, its spaces at both ends left out. */
    fun lineFingerprint(line: String): String = Fingerprint.of(line.trim().encodeToByteArray())

    /** Keeps [item]'s lines' rows whose line [text] still holds, and deletes the others. */
    fun carry(tables: CustomizationTables, item: String, text: String?) {
        val held = text?.lines()?.map(::lineFingerprint)?.toSet().orEmpty()
        for ((id, usage) in entries(tables)) if (usage.item == item && usage.line !in held) tables.deleteUsage(id)
    }

    /** Deletes the rows of [item], which the store let go: its lines' rows and its own. */
    fun dropItem(tables: CustomizationTables, item: String) {
        for ((id, usage) in entries(tables)) if (usage.item == item) tables.deleteUsage(id)
        for ((id, usage) in items(tables)) if (usage.of == item) tables.deleteUsage(id)
    }

    /** How many verified tasks the store has counted (spec 22.8.2): none without the row. */
    fun verified(tables: CustomizationTables): Long =
        tables.usage(UsageIds.VERIFIED_TASKS)?.payload?.let(RowCodec::verified)?.verified ?: 0

    /** Counts one more verified task and returns the new count. */
    fun countVerified(tables: CustomizationTables): Long {
        val count = verified(tables) + 1
        tables.putUsage(UsageRow(UsageIds.VERIFIED_TASKS, RowCodec.verifiedPayload(RowCodec.VerifiedTasks(count))))
        return count
    }

    private fun <T> rows(tables: CustomizationTables, read: (ByteArray) -> T?): Map<String, T> =
        tables.usages().mapNotNull { row -> row.payload?.let(read)?.let { row.id to it } }.toMap()
}
