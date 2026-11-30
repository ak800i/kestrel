package dev.kestrel.privacy

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.privacy.db.KestrelDatabase
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The database's migrations from each earlier version (design spec, section 13.4; design 9.2 of sub-project 7). Each test
 * uses a test-named database file of this library's own test app, so Kestrel's database is never touched.
 */
@RunWith(AndroidJUnit4::class)
class KestrelDatabaseMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val migrations = MigrationTestHelper(instrumentation, KestrelDatabase::class.java)

    @After
    fun deleteTheTestDatabase() {
        val context = instrumentation.targetContext
        context.deleteDatabase(MIGRATED)
        // Room's lock file beside the database, which deleteDatabase leaves.
        File("${context.getDatabasePath(MIGRATED).path}.lck").delete()
    }

    @Test
    fun version1MigratesToVersion2WithItsSettingsAndAnEmptyCredentialsTable() {
        migrations.createDatabase(MIGRATED, 1).apply {
            execSQL("INSERT INTO settings (name, payload) VALUES ('test-volume', X'07')")
            close()
        }

        val migrated = migrations.runMigrationsAndValidate(MIGRATED, 2, true)

        assertArrayEquals(byteArrayOf(7), migrated.blob("SELECT payload FROM settings WHERE name = 'test-volume'"))
        assertEquals(0, migrated.count("credentials"))
    }

    @Test
    fun version2MigratesToVersion3WithItsRowsAndEmptyTablesOfConversationsAndTheirIndex() {
        migrations.createDatabase(MIGRATED, 2).apply {
            execSQL("INSERT INTO settings (name, payload) VALUES ('test-volume', X'07')")
            execSQL("INSERT INTO credentials (id, payload) VALUES ('test-credential', X'08')")
            execSQL("INSERT INTO log_entries (log, timestamp_millis, payload) VALUES ('activity', 5, X'09')")
            close()
        }

        // Validation compares the migrated tables, their columns and the index on last_millis with the schema 3.json.
        val migrated = migrations.runMigrationsAndValidate(MIGRATED, 3, true)

        assertArrayEquals(byteArrayOf(7), migrated.blob("SELECT payload FROM settings WHERE name = 'test-volume'"))
        assertArrayEquals(byteArrayOf(8), migrated.blob("SELECT payload FROM credentials WHERE id = 'test-credential'"))
        assertArrayEquals(byteArrayOf(9), migrated.blob("SELECT payload FROM log_entries WHERE log = 'activity'"))
        assertEquals(0, migrated.count("conversations"))
        assertEquals(0, migrated.count("conversation_index"))
    }

    @Test
    fun version3MigratesToVersion4WithItsRowsAndEveryLogEntryClosed() {
        migrations.createDatabase(MIGRATED, 3).apply {
            execSQL("INSERT INTO log_entries (id, log, timestamp_millis, payload) VALUES (7, 'network', 1000, X'0102')")
            execSQL("INSERT INTO log_entries (id, log, timestamp_millis, payload) VALUES (8, 'activity', 1001, X'03')")
            execSQL(
                "INSERT INTO conversations (id, opened_millis, last_millis, open, commands, payload) " +
                    "VALUES ('test-conversation', 1, 2, 1, 3, X'0A')",
            )
            execSQL("INSERT INTO conversation_index (name, payload) VALUES ('test-shard', X'0B')")
            close()
        }

        // Validation compares the migrated tables, their columns and their indices with the schema 4.json.
        val migrated = migrations.runMigrationsAndValidate(MIGRATED, 4, true)

        assertArrayEquals(byteArrayOf(1, 2), migrated.blob("SELECT payload FROM log_entries WHERE id = 7"))
        assertEquals(1000L, migrated.number("SELECT timestamp_millis FROM log_entries WHERE id = 7"))
        assertEquals(2, migrated.count("log_entries"))
        assertEquals(0L, migrated.number("SELECT COUNT(*) FROM log_entries WHERE open <> 0"))
        assertArrayEquals(byteArrayOf(10), migrated.blob("SELECT payload FROM conversations WHERE id = 'test-conversation'"))
        assertEquals(1L, migrated.number("SELECT open FROM conversations WHERE id = 'test-conversation'"))
        assertArrayEquals(byteArrayOf(11), migrated.blob("SELECT payload FROM conversation_index WHERE name = 'test-shard'"))
    }

    // The A71's Kestrel is a build before plan 7C, so its database goes from version 2 through 3 to 4 at one install.
    @Test
    fun version2MigratesThroughVersion3ToVersion4WithItsRows() {
        migrations.createDatabase(MIGRATED, 2).apply {
            execSQL("INSERT INTO settings (name, payload) VALUES ('test-volume', X'07')")
            execSQL("INSERT INTO credentials (id, payload) VALUES ('test-credential', X'08')")
            execSQL("INSERT INTO log_entries (log, timestamp_millis, payload) VALUES ('network', 5, X'09')")
            close()
        }

        val migrated = migrations.runMigrationsAndValidate(MIGRATED, 4, true)

        assertArrayEquals(byteArrayOf(7), migrated.blob("SELECT payload FROM settings WHERE name = 'test-volume'"))
        assertArrayEquals(byteArrayOf(8), migrated.blob("SELECT payload FROM credentials WHERE id = 'test-credential'"))
        assertArrayEquals(byteArrayOf(9), migrated.blob("SELECT payload FROM log_entries WHERE log = 'network'"))
        assertEquals(0L, migrated.number("SELECT open FROM log_entries WHERE log = 'network'"))
        assertEquals(0, migrated.count("conversations"))
        assertEquals(0, migrated.count("conversation_index"))
    }

    // Plan 8A: kestrel-api37's database goes from version 4 to 5 with every row, and the new table's key takes a
    // conversation's events with it.
    @Test
    fun version4MigratesToVersion5WithItsRowsAndATableOfTurnEventsThatFollowsItsConversations() {
        migrations.createDatabase(MIGRATED, 4).apply {
            execSQL("INSERT INTO settings (name, payload) VALUES ('test-volume', X'07')")
            execSQL("INSERT INTO credentials (id, payload) VALUES ('test-credential', X'08')")
            execSQL("INSERT INTO log_entries (id, log, timestamp_millis, payload, open) VALUES (7, 'network', 1000, X'0102', 1)")
            execSQL(
                "INSERT INTO conversations (id, opened_millis, last_millis, open, commands, payload) " +
                    "VALUES ('test-conversation', 1, 2, 1, 3, X'0A')",
            )
            execSQL("INSERT INTO conversation_index (name, payload) VALUES ('test-shard', X'0B')")
            close()
        }

        // Validation compares the migrated tables, their columns, their indices and their foreign keys with the schema 5.json.
        val migrated = migrations.runMigrationsAndValidate(MIGRATED, 5, true)

        assertArrayEquals(byteArrayOf(7), migrated.blob("SELECT payload FROM settings WHERE name = 'test-volume'"))
        assertArrayEquals(byteArrayOf(8), migrated.blob("SELECT payload FROM credentials WHERE id = 'test-credential'"))
        assertArrayEquals(byteArrayOf(1, 2), migrated.blob("SELECT payload FROM log_entries WHERE id = 7"))
        assertEquals(1000L, migrated.number("SELECT timestamp_millis FROM log_entries WHERE id = 7"))
        assertEquals(1L, migrated.number("SELECT open FROM log_entries WHERE id = 7"))
        assertArrayEquals(byteArrayOf(10), migrated.blob("SELECT payload FROM conversations WHERE id = 'test-conversation'"))
        assertEquals(1L, migrated.number("SELECT opened_millis FROM conversations WHERE id = 'test-conversation'"))
        assertEquals(2L, migrated.number("SELECT last_millis FROM conversations WHERE id = 'test-conversation'"))
        assertEquals(1L, migrated.number("SELECT open FROM conversations WHERE id = 'test-conversation'"))
        assertEquals(3L, migrated.number("SELECT commands FROM conversations WHERE id = 'test-conversation'"))
        assertArrayEquals(byteArrayOf(11), migrated.blob("SELECT payload FROM conversation_index WHERE name = 'test-shard'"))
        assertEquals(0, migrated.count("turn_events"))
        migrated.execSQL("PRAGMA foreign_keys = ON")
        migrated.execSQL(
            "INSERT INTO turn_events (id, conversation_id, seq, command, run_id, kind, at_millis, summary, details) " +
                "VALUES ('test-event', 'test-conversation', 1, 1, NULL, 'owner-line', 3, X'0C', X'0D')",
        )
        migrated.execSQL("DELETE FROM conversations WHERE id = 'test-conversation'")
        assertEquals(0, migrated.count("turn_events"))
    }

    // The A71's Kestrel is a build before plan 7C, so its database goes from version 2 through 3 and 4 to 5 at one install.
    @Test
    fun version2MigratesThroughVersions3And4ToVersion5WithItsRows() {
        migrations.createDatabase(MIGRATED, 2).apply {
            execSQL("INSERT INTO settings (name, payload) VALUES ('test-volume', X'07')")
            execSQL("INSERT INTO credentials (id, payload) VALUES ('test-credential', X'08')")
            execSQL("INSERT INTO log_entries (log, timestamp_millis, payload) VALUES ('network', 5, X'09')")
            close()
        }

        val migrated = migrations.runMigrationsAndValidate(MIGRATED, 5, true)

        assertArrayEquals(byteArrayOf(7), migrated.blob("SELECT payload FROM settings WHERE name = 'test-volume'"))
        assertArrayEquals(byteArrayOf(8), migrated.blob("SELECT payload FROM credentials WHERE id = 'test-credential'"))
        assertArrayEquals(byteArrayOf(9), migrated.blob("SELECT payload FROM log_entries WHERE log = 'network'"))
        assertEquals(5L, migrated.number("SELECT timestamp_millis FROM log_entries WHERE log = 'network'"))
        assertEquals(0L, migrated.number("SELECT open FROM log_entries WHERE log = 'network'"))
        assertEquals(0, migrated.count("conversations"))
        assertEquals(0, migrated.count("conversation_index"))
        assertEquals(0, migrated.count("turn_events"))
    }

    private fun SupportSQLiteDatabase.number(sql: String): Long =
        query(sql).use { rows ->
            rows.moveToFirst()
            rows.getLong(0)
        }

    private fun SupportSQLiteDatabase.blob(sql: String): ByteArray =
        query(sql).use { rows ->
            rows.moveToFirst()
            rows.getBlob(0)
        }

    private fun SupportSQLiteDatabase.count(table: String): Int =
        query("SELECT COUNT(*) FROM $table").use { rows ->
            rows.moveToFirst()
            rows.getInt(0)
        }

    private companion object {
        const val MIGRATED = "test-migration.db"
    }
}
