package dev.kestrel.app.conversation

import android.app.AlarmManager
import android.os.Handler
import android.os.Looper
import dev.kestrel.conversation.engine.WakeAlarm

/**
 * Wakes the phone for the end of a wait for a time that the owner named (main spec 11.7). An exact alarm with a listener
 * needs no permission, unlike one with a PendingIntent, and lives as long as Kestrel's process, which the goal service keeps.
 * Android delivers it on time while the phone sleeps, except in deep Doze (unused, unplugged and still for about an hour),
 * where it comes with Android's next maintenance window. [report] gets a refusal by its class; the wait then ends when the
 * phone wakes up.
 */
internal class AndroidWakeAlarm(private val alarms: AlarmManager, private val report: (String, Throwable) -> Unit) : WakeAlarm {
    private val main = Handler(Looper.getMainLooper())

    override fun set(sinceBootMillis: Long, wake: () -> Unit): () -> Unit {
        val listener = AlarmManager.OnAlarmListener { wake() }
        try {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, sinceBootMillis, TAG, listener, main)
        } catch (e: SecurityException) {
            report("Setting the alarm of a wait", e)
        }
        return { alarms.cancel(listener) }
    }

    override fun toString(): String = "AndroidWakeAlarm"

    private companion object {
        const val TAG = "kestrel:wait"
    }
}
