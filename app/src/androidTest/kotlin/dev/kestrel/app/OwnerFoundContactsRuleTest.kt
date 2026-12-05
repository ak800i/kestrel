package dev.kestrel.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * [OwnerFoundContactsRule] on settings of its own, in a database in memory under a test key, never the owner's: the
 * names are made up.
 */
@RunWith(AndroidJUnit4::class)
class OwnerFoundContactsRuleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kestrel.test.found.${System.nanoTime()}"
    private val database = Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java).build()
    private val settings = SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(alias).get() })
    private val rule = OwnerFoundContactsRule { settings }
    private val kept = listOf("Kestrel Rule Test A", "Kestrel Rule Test B")

    @After
    fun cleanUp() {
        database.close()
        KeystoreErasableKey.of(alias).erase()
    }

    private fun run(body: suspend () -> Unit) = rule.apply(
        object : Statement() {
            override fun evaluate() = runBlocking { body() }
        },
        Description.EMPTY,
    ).evaluate()

    private fun names() = runBlocking { settings.read(SettingKeys.FOUND_CONTACTS) }

    @Test
    fun theNamesThatATestChangedArePutBack() {
        runBlocking { settings.set(SettingKeys.FOUND_CONTACTS, kept) }

        run { settings.set(SettingKeys.FOUND_CONTACTS, listOf("Kestrel Writer Test")) }

        assertEquals(StoredSetting.Value(kept), names())
    }

    @Test
    fun aFailedTestHasTheNamesPutBackAndKeepsItsOwnFailure() {
        runBlocking { settings.set(SettingKeys.FOUND_CONTACTS, kept) }
        val failure = AssertionError("the test's own failure")

        val thrown = assertThrows(AssertionError::class.java) {
            run {
                settings.set(SettingKeys.FOUND_CONTACTS, emptyList())
                throw failure
            }
        }

        assertSame(failure, thrown)
        assertEquals(StoredSetting.Value(kept), names())
    }

    // Nothing stored reads as no names, so the empty list that "Delete history" leaves stands for it.
    @Test
    fun noStoredNamesComeBackAsNoNames() {
        run { settings.set(SettingKeys.FOUND_CONTACTS, listOf("Kestrel Writer Test")) }

        assertEquals(StoredSetting.Value(emptyList<String>()), names())
    }

    @Test
    fun namesThatCannotBeReadStopTheTestBeforeItActsAndStayAsTheyAre() {
        val damaged = SettingRow(SettingKeys.FOUND_CONTACTS.name, byteArrayOf(1, 2, 3))
        runBlocking { database.settingsDao().put(damaged) }
        var ran = false

        val thrown = assertThrows(AssertionError::class.java) { run { ran = true } }

        assertFalse(ran)
        assertTrue(thrown.message!!.startsWith("The owner's found contacts cannot be read"))
        assertTrue(names() is StoredSetting.Unreadable)
        assertTrue(runBlocking { database.settingsDao().get(SettingKeys.FOUND_CONTACTS.name) }!!.payload.contentEquals(damaged.payload))
    }
}
