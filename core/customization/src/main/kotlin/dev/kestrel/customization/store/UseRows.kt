package dev.kestrel.customization.store

import dev.kestrel.customization.review.LineDiff

/**
 * The usage rows of a store's transaction (spec 22.3.2, 22.8.2 and 22.8.3; plans 8E and 8H): each line's [EntryUsage] and
 * each whole item's [ItemUsage], found among the usage rows by their payloads, each by its random id, the unit's stable
 * id; the lines' rows following their lines through each new revision ([follow]); both kinds gone with their item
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

    /**
     * The one step of every commit of [item] that follows its units from the lines of its approved revision until now
     * ([before], null for a new item) to the new revision's ([after]), by [lines] (plan 8H, "Changes to the design" 3, 4 and
     * 5), and the only place that makes a line's row. A row whose line [after] still holds keeps it, also when the line
     * moved; then Myers' diff pairs the other old lines with the new ones inside each changed block, by position, and a
     * paired row takes its new line, its id and counts kept, and becomes the owner's only when the new line is his. A new
     * line, and a changed one that pairs with no row, is the commit's: learned by its seed or [lines]' default, with a new
     * row stamped [now], or the owner's with none (a changed line of his stays his); a seed's counts and notes join its
     * line's row, which they make when the line has none. Every other row of [item] goes, as no line holds it. A commit
     * that is all the owner's ([LineOrigin.OWNER]) makes the item's own usage his.
     */
    fun follow(tables: CustomizationTables, item: String, before: ItemLines.Lines?, after: ItemLines.Lines, lines: LineOrigin, now: UseStamp, newId: () -> String) {
        val old = before?.let(::units).orEmpty()
        val new = units(after)
        val held = old.toSet()
        val holds = new.toSet()
        val rows = entries(tables).filterValues { it.item == item }
        val byLine = rows.entries.groupBy({ it.value.line }, { it.key to it.value }).mapValues { it.value.first() }
        val paired = LineDiff.pairs(old, new).entries.filter { (o, n) -> old[o] !in holds && new[n] !in held }.associate { (o, n) -> new[n] to old[o] }
        val seeds = lines.seeds.entries.associate { (line, seed) -> lineFingerprint(line) to seed }
        val kept = mutableSetOf<String>()
        for (line in new.distinct()) {
            val seed = seeds[line]
            val changed = line !in held
            val previous = byLine[line] ?: paired[line]?.let(byLine::get)
            val written = seed?.provenance ?: lines.default
            val provenance = when {
                previous == null -> if (changed && line !in paired) written else Provenance.OWNER
                changed && written == Provenance.OWNER -> Provenance.OWNER
                else -> previous.second.provenance
            }
            if (previous == null && provenance == Provenance.OWNER && seed?.counts != true) continue
            val usage = previous?.second
            val id = previous?.first ?: newId()
            kept += id
            if (usage != null && seed == null && usage.line == line && usage.provenance == provenance) continue
            putEntry(
                tables, id,
                EntryUsage(
                    item, line, provenance,
                    (usage?.proposals ?: 0) + (seed?.proposals ?: 0),
                    (usage?.failedRuns ?: 0) + (seed?.strikes ?: 0),
                    usage?.converted.orEmpty() + seed?.converted.orEmpty(),
                    usage?.uses ?: 0,
                    usage?.since ?: now,
                ),
            )
        }
        for (id in rows.keys - kept) tables.deleteUsage(id)
        if (lines == LineOrigin.OWNER) ownersItem(tables, item)
    }

    // The item's own usage becomes the owner's: his revision of it (plan 8H, "Changes to the design" 4).
    private fun ownersItem(tables: CustomizationTables, item: String) {
        val (id, usage) = itemRow(tables, item)?.takeIf { it.second.provenance != Provenance.OWNER } ?: return
        putItem(tables, id, ItemUsage(usage.of, Provenance.OWNER, usage.uses, usage.since, usage.failedRuns, usage.replays))
    }

    // An item's units that have lines, in their order, by their fingerprints: its memory entries and its route lines.
    private fun units(lines: ItemLines.Lines): List<String> = (lines.entries + lines.routes).map(::lineFingerprint)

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
