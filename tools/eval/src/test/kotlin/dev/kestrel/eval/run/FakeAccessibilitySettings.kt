package dev.kestrel.eval.run

/**
 * [AccessibilitySettings] of a fake device: its [settings] now, which a test changes as a run would, and the saves and
 * restores that the steps asked for; a restore puts the settings back unless [restores] says it fails.
 */
class FakeAccessibilitySettings(var settings: Map<String, String> = mapOf("accessibility_enabled" to "1", "enabled_accessibility_services" to KESTREL)) : AccessibilitySettings {
    val calls = mutableListOf<String>()
    var restores = true

    override fun save(): Map<String, String> {
        calls += "save"
        return settings
    }

    override fun restore(saved: Map<String, String>): Boolean {
        calls += "restore"
        if (restores) settings = saved
        return restores
    }

    companion object {
        const val KESTREL = "dev.kestrel/dev.kestrel.app.KestrelAccessibilityService"
    }
}
