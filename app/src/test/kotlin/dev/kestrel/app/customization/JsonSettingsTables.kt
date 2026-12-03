package dev.kestrel.app.customization

import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsTables
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The settings' JSON by name, as SettingsStore stores it before its encryption, read strictly, for the JVM tests (plan 8E). */
internal class JsonSettingsTables(val stored: MutableMap<String, String> = mutableMapOf()) : SettingsTables {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override fun <T> read(key: SettingKey<T>): StoredSetting<T> {
        val text = stored[key.name] ?: return StoredSetting.Absent
        return try {
            StoredSetting.Value(json.decodeFromString(key.serializer, text))
        } catch (e: SerializationException) {
            StoredSetting.Unreadable(StoredSetting.Reason.FORMAT)
        }
    }

    override fun <T> set(key: SettingKey<T>, value: T) {
        stored[key.name] = json.encodeToString(key.serializer, value)
    }

    override fun delete(key: SettingKey<*>) {
        stored.remove(key.name)
    }
}
