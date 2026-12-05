package dev.kestrel.app

import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.runBlocking
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Keeps the owner's found contacts, the names that recent tasks found (plan 8F; spec 13.5), as they were around a device
 * test that changes them in the real graph's [settings]: a task's find_contact adds names, and "Delete history" or the
 * hook `found-contacts -Clear` deletes them. It reads them strictly before the test, and fails before the test acts when
 * they cannot be read, so that a stored value that fails its check is left as it is; after the test, on every exit path,
 * it puts them back and reads them again. Nothing stored is the same as no names, as the app reads it, so that comes back
 * as the empty list that "Delete history" leaves.
 *
 * Its failures name counts and fixed words only, never a name (process rule of 2026-12-04): they reach logcat, the test
 * reports and the logs. A failure to put them back is added to the test's own failure, never in its place.
 */
class OwnerFoundContactsRule(
    private val settings: () -> SettingsStore = {
        (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KestrelApplication).graph.settings
    },
) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val kept = runBlocking { save() }
            var failure: Throwable? = null
            try {
                base.evaluate()
            } catch (e: Throwable) {
                failure = e
                throw e
            } finally {
                try {
                    runBlocking { restore(kept) }
                } catch (e: Throwable) {
                    failure?.addSuppressed(e) ?: throw e
                }
            }
        }
    }

    private suspend fun save(): List<String> = when (val stored = settings().read(SettingKeys.FOUND_CONTACTS)) {
        StoredSetting.Absent -> SettingKeys.FOUND_CONTACTS.default
        is StoredSetting.Value -> stored.value
        is StoredSetting.Unreadable -> throw AssertionError("The owner's found contacts cannot be read (${stored.reason}), so the test changes nothing")
    }

    private suspend fun restore(kept: List<String>) {
        settings().set(SettingKeys.FOUND_CONTACTS, kept)
        val back = settings().read(SettingKeys.FOUND_CONTACTS)
        if (back != StoredSetting.Value(kept)) {
            val count = (back as? StoredSetting.Value)?.value?.size?.toString() ?: back.javaClass.simpleName
            throw AssertionError("The owner's found contacts were not put back: ${kept.size} names before the test, $count after it")
        }
    }
}
