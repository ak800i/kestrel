package dev.kestrel.testapp

import android.os.Bundle
import android.widget.SeekBar
import androidx.activity.ComponentActivity

/**
 * A slider of 8 levels that takes its value only at the end of a touch and then rebuilds the screen, as One UI's Font size
 * does when the font scale changes (plan 9C, Task 22). The status names the level that it took.
 */
class RebuildingSliderActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = fixturePage("Slider fixture")
        val status = page.addStatus()
        status.text = "Level $level"
        page.addView(
            SeekBar(this).apply {
                id = R.id.seek_bar
                max = LEVELS - 1
                progress = level
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) = Unit

                    override fun onStartTrackingTouch(bar: SeekBar) = Unit

                    override fun onStopTrackingTouch(bar: SeekBar) {
                        level = bar.progress
                        recreate()
                    }
                })
            },
        )
    }

    companion object {
        private const val LEVELS = 8
        private var level = 2
    }
}
