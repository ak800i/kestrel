package dev.kestrel.testapp

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.widget.TextView

/** The evaluation supplies the result only after Kestrel has started waiting, without opening a second window. */
class ProgressActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var result: TextView
    private val completed = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val marker = intent.getStringExtra("marker") ?: return
            status.text = "Done"
            result.text = "Result: $marker"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = fixturePage("Export")
        status = TextView(this).apply { text = "Preparing" }.also(page::addView)
        result = TextView(this).apply { text = "Result: pending" }.also(page::addView)
        registerReceiver(completed, IntentFilter("dev.kestrel.testapp.COMPLETE"), Manifest.permission.DUMP, null, RECEIVER_EXPORTED)
    }

    override fun onDestroy() {
        unregisterReceiver(completed)
        super.onDestroy()
    }
}
