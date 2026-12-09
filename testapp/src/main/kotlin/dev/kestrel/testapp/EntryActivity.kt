package dev.kestrel.testapp

import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Bundle

/**
 * Chooses the app's one launcher entry, which the agent's open_app opens: the fixture list (`FixturesEntry`, the default),
 * or the Views page (`ViewsEntry`, with the extra `entry` = `views`), which the upgrade test turns on so that the routine
 * that an old release records opens no activity by a tap (scripts\upgrade-test.ps1). The other entry is turned off, so that
 * the agent's app list still names this package once. It shows nothing and closes.
 */
class EntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = intent.getStringExtra(EXTRA_ENTRY) == VIEWS
        set(FIXTURES_ENTRY, on = !views)
        set(VIEWS_ENTRY, on = views)
        finish()
    }

    private fun set(entry: String, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        packageManager.setComponentEnabledSetting(ComponentName(this, "$packageName$entry"), state, PackageManager.DONT_KILL_APP)
    }

    private companion object {
        const val EXTRA_ENTRY = "entry"
        const val VIEWS = "views"
        const val FIXTURES_ENTRY = ".FixturesEntry"
        const val VIEWS_ENTRY = ".ViewsEntry"
    }
}
