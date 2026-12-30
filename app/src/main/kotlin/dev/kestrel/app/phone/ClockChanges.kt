package dev.kestrel.app.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/** Tells when the phone's clock or its zone is set, by the owner or by the network. */
internal fun interface ClockChanges {
    /** Calls [changed] at every change until the watch stops, on the main thread. */
    fun watch(changed: () -> Unit): PhoneWatch
}

internal class AndroidClockChanges(private val context: Context) : ClockChanges {
    override fun watch(changed: () -> Unit): PhoneWatch {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = changed()
        }
        val filter = IntentFilter(Intent.ACTION_TIME_CHANGED).apply { addAction(Intent.ACTION_TIMEZONE_CHANGED) }
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        return PhoneWatch { context.unregisterReceiver(receiver) }
    }

    override fun toString(): String = "AndroidClockChanges"
}
