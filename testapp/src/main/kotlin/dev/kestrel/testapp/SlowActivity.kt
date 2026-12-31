package dev.kestrel.testapp

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.widget.Button

class SlowActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            Button(this).apply {
                isAllCaps = false
                text = "Slow fixture"
                setOnClickListener {
                    setOnClickListener(null)
                    // Keep the next input event waiting past Android's five-second deadline, then recover.
                    SystemClock.sleep(8_000)
                    text = "Recovered"
                }
            },
        )
    }
}
