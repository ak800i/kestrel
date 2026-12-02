package dev.kestrel.app.customization.folder

import dev.kestrel.customization.folder.FolderSetting
import dev.kestrel.customization.folder.FolderSettings
import dev.kestrel.customization.folder.ScanCursor
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore

/**
 * A context's folder settings in its encrypted settings (spec 22.3.2 and 22.9.1; plan 8D): the owner's settings, or an
 * evaluation session's own settings table, under the same two keys.
 */
internal class SettingsFolderStore(
    private val settings: SettingsStore,
    private val folderKey: SettingKey<FolderSetting> = FOLDER,
    private val scanKey: SettingKey<ScanCursor> = SCAN,
) : FolderSettings {
    override suspend fun setting(): FolderSetting = settings.get(folderKey)

    override suspend fun setSetting(value: FolderSetting) = settings.set(folderKey, value)

    override suspend fun cursor(): ScanCursor = settings.get(scanKey)

    override suspend fun setCursor(value: ScanCursor) = settings.set(scanKey, value)

    override fun toString(): String = "SettingsFolderStore"

    companion object {
        /** The folder's grant and state (spec 22.3.2, `CUSTOMIZATION_FOLDER`). */
        val FOLDER = SettingKey("customization-folder", FolderSetting.serializer(), FolderSetting())

        /** The scan's cursor (spec 22.9.1's table). */
        val SCAN = SettingKey("customization-scan", ScanCursor.serializer(), ScanCursor())
    }
}
