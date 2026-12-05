package dev.kestrel.testapp

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.WindowInsets
import android.widget.Button

/**
 * A window where Android rests an app that does not draw edge to edge, such as on the A71's Android 13 or an app that
 * targets an API level below 35: inside the system bars and the display cutout (fix 95 of plan 8F, review). The place
 * check must count it as resting there. Android 17 lays out every app that targets API level 35 or later edge to edge,
 * whatever its insets settings say, so the fixture sets its window's position and size itself, from the screen's insets.
 */
class InsetActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val metrics = windowManager.maximumWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        window.setGravity(Gravity.TOP or Gravity.START)
        window.attributes = window.attributes.apply {
            x = insets.left
            y = insets.top
            width = metrics.bounds.width() - insets.left - insets.right
            height = metrics.bounds.height() - insets.top - insets.bottom
        }
        val page = fixturePage("Inset fixture")
        page.addView(Button(this).apply { text = "Inset action" })
    }
}
