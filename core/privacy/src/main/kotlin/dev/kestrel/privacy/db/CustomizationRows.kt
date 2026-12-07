package dev.kestrel.privacy.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/**
 * One customization (main spec 22.3.2; plan 8C, version 6 of the database): its id, kind, state and time of change as
 * plain columns, and its payload (its path and its approved and previous revisions), encrypted under the key
 * kestrel.customizations and bound to `customization_items/<id>/<kind>/<state>`.
 */
@Entity(tableName = "customization_items")
class CustomizationItemRow(
    @PrimaryKey val id: String,
    val kind: String,
    val state: String,
    @ColumnInfo(name = "changed_millis") val changedMillis: Long,
    val payload: ByteArray,
)

/** One immutable revision of an item, whose foreign key deletes it with its item. */
@Entity(
    tableName = "customization_revisions",
    foreignKeys = [ForeignKey(entity = CustomizationItemRow::class, parentColumns = ["id"], childColumns = ["item_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("item_id")],
)
class CustomizationRevisionRow(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "created_millis") val createdMillis: Long,
    val payload: ByteArray,
)

/** An item's plain columns, without its payload: a reader that needs only these decrypts nothing (plan cln-99). */
class CustomizationItemHead(
    val id: String,
    val kind: String,
    val state: String,
    @ColumnInfo(name = "changed_millis") val changedMillis: Long,
)

/** A revision's plain columns, without its payload. */
class CustomizationRevisionHead(
    val id: String,
    @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "created_millis") val createdMillis: Long,
)

/** One candidate; a new file's has no item, and an item's candidates go with it. */
@Entity(
    tableName = "customization_candidates",
    foreignKeys = [ForeignKey(entity = CustomizationItemRow::class, parentColumns = ["id"], childColumns = ["item_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("item_id"), Index("import_id")],
)
class CustomizationCandidateRow(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "item_id") val itemId: String?,
    @ColumnInfo(name = "import_id") val importId: String?,
    @ColumnInfo(name = "created_millis") val createdMillis: Long,
    val payload: ByteArray,
)

/** The usage of an item, an entry or a path (main spec 22.3.2), by its stable id. */
@Entity(tableName = "customization_usage")
class CustomizationUsageRow(@PrimaryKey val id: String, val payload: ByteArray)

/**
 * The store of customizations' tables (plan 8C). Its functions block: `CustomizationArchiveStore` runs them on its own
 * dispatcher, inside one transaction of the database per call. An item's and a usage row's put is an upsert, which
 * updates a row in place and so never deletes an item's revisions, as a replace would through the foreign key.
 */
@Dao
abstract class CustomizationDao {
    @Query("SELECT * FROM customization_items")
    abstract fun items(): List<CustomizationItemRow>

    @Query("SELECT * FROM customization_items WHERE state = :state")
    abstract fun items(state: String): List<CustomizationItemRow>

    @Query("SELECT id, kind, state, changed_millis FROM customization_items")
    abstract fun itemHeads(): List<CustomizationItemHead>

    @Query("SELECT * FROM customization_items WHERE id = :id")
    abstract fun item(id: String): CustomizationItemRow?

    @Upsert
    abstract fun putItem(row: CustomizationItemRow)

    @Query("DELETE FROM customization_items WHERE id = :id")
    abstract fun deleteItem(id: String): Int

    /** Every revision, as stored, for the debug build's snapshot of the owner's store. */
    @Query("SELECT * FROM customization_revisions")
    abstract fun revisions(): List<CustomizationRevisionRow>

    @Query("SELECT id, item_id, created_millis FROM customization_revisions")
    abstract fun revisionHeads(): List<CustomizationRevisionHead>

    @Query("SELECT * FROM customization_revisions WHERE id = :id")
    abstract fun revision(id: String): CustomizationRevisionRow?

    @Insert
    abstract fun insertRevision(row: CustomizationRevisionRow)

    @Query("DELETE FROM customization_revisions WHERE id = :id")
    abstract fun deleteRevision(id: String): Int

    @Query("SELECT * FROM customization_candidates")
    abstract fun candidates(): List<CustomizationCandidateRow>

    @Query("SELECT * FROM customization_candidates WHERE id = :id")
    abstract fun candidate(id: String): CustomizationCandidateRow?

    @Insert
    abstract fun insertCandidate(row: CustomizationCandidateRow)

    @Query("DELETE FROM customization_candidates WHERE id = :id")
    abstract fun deleteCandidate(id: String): Int

    @Query("SELECT * FROM customization_usage WHERE id = :id")
    abstract fun usage(id: String): CustomizationUsageRow?

    /** Every usage row (plan 8E): the store reads its entries' rows among them by their payloads. */
    @Query("SELECT * FROM customization_usage")
    abstract fun usages(): List<CustomizationUsageRow>

    @Upsert
    abstract fun putUsage(row: CustomizationUsageRow)

    @Query("DELETE FROM customization_usage WHERE id = :id")
    abstract fun deleteUsage(id: String): Int

    /** Whether nothing is stored: a revision exists only with its item. */
    @Query("SELECT NOT EXISTS (SELECT 1 FROM customization_items) AND NOT EXISTS (SELECT 1 FROM customization_candidates) AND NOT EXISTS (SELECT 1 FROM customization_usage)")
    abstract fun isEmpty(): Boolean

    /** "Delete all customizations" (main spec 22.3.8): every row of the four tables, in one transaction. */
    @Transaction
    open fun deleteAll() {
        deleteAllCandidates()
        deleteAllRevisions()
        deleteAllItems()
        deleteAllUsage()
    }

    @Query("DELETE FROM customization_candidates")
    protected abstract fun deleteAllCandidates(): Int

    @Query("DELETE FROM customization_revisions")
    protected abstract fun deleteAllRevisions(): Int

    @Query("DELETE FROM customization_items")
    protected abstract fun deleteAllItems(): Int

    @Query("DELETE FROM customization_usage")
    protected abstract fun deleteAllUsage(): Int
}
