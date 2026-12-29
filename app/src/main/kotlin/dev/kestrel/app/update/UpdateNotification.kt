package dev.kestrel.app.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import dev.kestrel.app.KestrelNotification
import dev.kestrel.app.MainActivity
import dev.kestrel.app.R
import dev.kestrel.app.settings.SettingsPage

/**
 * The update's notification (D57), without a sound: a tap opens the page About Kestrel, where the owner decides, so no other
 * app can start an update through it. Without the notification permission it posts nothing.
 */
internal class UpdateNotification(private val context: Context) : UpdateNotices {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    override fun available(version: String) = post("Kestrel $version is available", "Tap to see what's new and to update.")

    override fun ready(version: String) = post("Kestrel $version is ready", "Tap, and then tap Install.")

    override fun stopped(problem: UpdateProblem) = post("Kestrel's update stopped", UpdateTexts.problem(problem))

    override fun updated(version: String) = post("Kestrel is now version $version", "Tap to see what's new.")

    override fun clear() = notifications.cancel(ID)

    private fun post(title: String, text: String) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.updates_channel), NotificationManager.IMPORTANCE_LOW))
        val page = MainActivity.freshIntent(context).putExtra(MainActivity.EXTRA_PAGE, SettingsPage.ABOUT.name)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(context, 0, page, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        notifications.notify(ID, notification)
    }

    private companion object {
        val ID = KestrelNotification.UPDATE.id
        const val CHANNEL = "updates"
    }
}
