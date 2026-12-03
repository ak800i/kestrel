package dev.kestrel.privacy.settings

/**
 * The settings inside one transaction of their database (spec 22.5.6; plan 8E), which
 * `CustomizationArchive.writeWithSettings` gives with the store's rows of the same database, so that the conversion of
 * the old memory reads its key, writes the store, sets its marker and deletes the key all at once. Its reads are strict,
 * by [SettingsStore.read]'s one decoding: they never delete a value that fails its check, so that a key that cannot be
 * read stays for a later version. Its calls block, on the transaction's own thread.
 */
interface SettingsTables {
    fun <T> read(key: SettingKey<T>): StoredSetting<T>

    fun <T> set(key: SettingKey<T>, value: T)

    fun delete(key: SettingKey<*>)
}
