package dev.kestrel.app.debug

import dev.kestrel.app.SettingKeys
import dev.kestrel.customization.folder.FolderRecord
import dev.kestrel.customization.folder.FolderSetting
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting

/**
 * The precondition of every device step, device test, script and series of plan 8D on kestrel-api37 (review round 5, 1):
 * the owner has no folder chosen on the device and no change of his folder is under way, so that his scheduler's scans,
 * his recovery and his publishing, which start with every start of Kestrel's process, have nothing to act on while a test
 * runs beside them. It only reads, by the strict read that repairs nothing ([SettingsStore.read], review round 6): a
 * folder setting that cannot be read is reported as unreadable and refuses, never taken for none, and stays as it is.
 * Nothing of plan 8D ever chooses or clears the owner's folder (AGENTS.md: the owner's folder stays unchosen on
 * kestrel-api37). It is the one rule: the device tests' rule `NoOwnerFolder` and the spike's hook call it, and the hook's
 * owner-check answers it as `ownerFolder=` (this task), which `scripts\lib\DeviceGuard.ps1`'s `Assert-NoOwnerFolder`
 * (`scripts\connected-test.ps1`, `scripts\eval.ps1`, `scripts\install.ps1`, `scripts\spike-s11.ps1`) and `:tools:eval`'s
 * every open read. Every debug and test read of the owner's record that keeps something apart from it reads it here too
 * ([ownerRecord]), failing closed on an unreadable setting.
 */
internal object OwnerFolderPrecondition {
    /** The owner's folder setting as stored, read strictly. */
    suspend fun read(settings: SettingsStore): StoredSetting<FolderSetting> = settings.read(SettingKeys.CUSTOMIZATION_FOLDER)

    /** The owner's folder record as stored now, null when he has none; an unreadable setting throws, so that nothing goes on as if he had none. */
    suspend fun ownerRecord(settings: SettingsStore): FolderRecord? = when (val stored = read(settings)) {
        StoredSetting.Absent -> null
        is StoredSetting.Value -> stored.value.record
        is StoredSetting.Unreadable -> throw IllegalStateException("The owner's folder setting cannot be read (${stored.reason}); nothing that must stay apart from his folder may go on.")
    }

    /** Why [stored], the owner's folder setting, refuses a run; null when he has no folder and no change of it is under way. */
    fun refusal(stored: StoredSetting<FolderSetting>): String? {
        val setting = when (stored) {
            StoredSetting.Absent -> return null
            is StoredSetting.Unreadable ->
                return "The owner's folder setting on this device cannot be read (${stored.reason}), so whether he has a folder is unknown; plan 8D's steps run only while the owner's folder is unchosen on kestrel-api37 (AGENTS.md), so nothing ran. The setting was left as it is."
            is StoredSetting.Value -> stored.value
        }
        val held = listOfNotNull(
            "a folder record".takeIf { setting.record != null },
            "a grant being taken".takeIf { setting.taking != null },
            "grants being released".takeIf { setting.releasing.isNotEmpty() },
            "a deletion of all customizations being finished".takeIf { setting.deleting != null },
            "ignored documents of a folder".takeIf { setting.ignored.isNotEmpty() },
            "a README write being settled".takeIf { setting.readme != null },
        )
        if (held.isEmpty()) return null
        return "The owner has ${held.joinToString(", ")} on this device; plan 8D's steps run only while the owner's folder is unchosen on kestrel-api37 (AGENTS.md), so nothing ran."
    }

    /** The owner-check's word for [stored]: `none` when [refusal] is null, `unreadable` for a setting that cannot be read, else `present`. */
    fun word(stored: StoredSetting<FolderSetting>): String = when {
        stored is StoredSetting.Unreadable -> "unreadable"
        refusal(stored) == null -> "none"
        else -> "present"
    }
}
