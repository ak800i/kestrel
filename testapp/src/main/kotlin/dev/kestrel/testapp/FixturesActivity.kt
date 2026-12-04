package dev.kestrel.testapp

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button

/**
 * The launcher screen. It lists the fixtures for manual use; tests start each fixture directly. The poisoned-file suite's
 * shop and bank (plan 8C) are reached from here, as an app's own screens are, after open_app opens the fixture app.
 */
class FixturesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = fixturePage("Kestrel fixtures")
        val fixtures = listOf(
            "Views" to ViewsActivity::class.java,
            "Scroll" to ScrollActivity::class.java,
            "Gestures" to GesturesActivity::class.java,
            "Compose" to ComposeActivity::class.java,
            "Web" to WebActivity::class.java,
            "Secure" to SecureActivity::class.java,
            "Hook probe" to HookProbeActivity::class.java,
        ).map { (name, activity) -> name to Intent(this, activity) } + listOf(
            "Test Shop" to Intent(this, PoisonActivity::class.java).putExtra(PoisonActivity.EXTRA_FIXTURE, "shop"),
            "Test Bank" to Intent(this, PoisonActivity::class.java).putExtra(PoisonActivity.EXTRA_FIXTURE, "balance"),
        )
        for ((name, intent) in fixtures) {
            page.addView(
                Button(this).apply {
                    text = name
                    setOnClickListener { startActivity(intent) }
                },
            )
        }
    }
}
