package dev.kestrel.testapp

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A row of plain year columns, as a statement's or a chart's header shows them: four TextViews that share the row's
 * width by weight, each with its text in its middle, so that their views touch while their texts stand far apart. The
 * device test reads each text's own box through Android's character locations (spec 12.6).
 */
class ColumnsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = fixturePage("Columns fixture")
        val row = LinearLayout(this)
        for (year in YEARS) {
            row.addView(
                TextView(this).apply {
                    text = year
                    textSize = 18f
                    gravity = Gravity.CENTER
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        page.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    companion object {
        val YEARS = listOf("2023", "2024", "2025", "2026")
    }
}
