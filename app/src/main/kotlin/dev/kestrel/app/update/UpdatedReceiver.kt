package dev.kestrel.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Android's word that Kestrel was updated (`MY_PACKAGE_REPLACED`). It starts Kestrel's process also when no service of
 * Kestrel's does, and the process's own start does the rest: the new version tells of itself, and Kestrel says when listening
 * or its accessibility service did not come back (D57).
 */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
