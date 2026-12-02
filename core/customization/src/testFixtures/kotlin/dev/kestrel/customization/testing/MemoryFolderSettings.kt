package dev.kestrel.customization.testing

import dev.kestrel.customization.folder.FolderSetting
import dev.kestrel.customization.folder.FolderSettings
import dev.kestrel.customization.folder.ScanCursor

/** A context's folder settings in memory, for the JVM tests (plan 8D). */
class MemoryFolderSettings(var value: FolderSetting = FolderSetting(), var scan: ScanCursor = ScanCursor()) : FolderSettings {
    override suspend fun setting(): FolderSetting = value

    override suspend fun setSetting(value: FolderSetting) {
        this.value = value
    }

    override suspend fun cursor(): ScanCursor = scan

    override suspend fun setCursor(value: ScanCursor) {
        scan = value
    }
}
