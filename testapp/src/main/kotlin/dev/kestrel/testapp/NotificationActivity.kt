package dev.kestrel.testapp

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Parcelable

/**
 * Posts the fixture notification and closes at once, for "expand", "collapse" and "dismiss" in the notification shade
 * (design spec, Appendix A): a notification with a long text, which the shade can expand, and an action. With the extra
 * `cancel` it removes the notification instead. With the extra `headsUp` it posts a second notification on a channel of
 * high importance, which Android shows as a heads-up, with [MARKER] in its text, which no observation may hold (design
 * D9 of sub-project 5). With the extra `marker` it posts a notification titled "Kestrel test <marker>" whose text is "A
 * reminder about <marker>.", which :tools:eval's notification-read reads back (design D17 of sub-project 6). For a task that
 * waits for a notification (main spec 11.7), the extra `chat` posts a messenger's notification with the messages "Ana:hi|:ok",
 * where no name is the phone's owner, and the extra `progress` a download's, which is finished at 100. The tests grant the
 * test app the notification permission.
 */
class NotificationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val notifications = getSystemService(NotificationManager::class.java)
        if (intent.getBooleanExtra(EXTRA_CANCEL, false)) {
            notifications.cancel(ID)
            notifications.cancel(HEADS_UP_ID)
            notifications.cancel(MARKER_ID)
            notifications.cancel(CHAT_ID)
            notifications.cancel(DOWNLOAD_ID)
        } else if (intent.getStringExtra(EXTRA_CHAT) != null) {
            postChat(notifications, checkNotNull(intent.getStringExtra(EXTRA_CHAT)))
        } else if (intent.hasExtra(EXTRA_PROGRESS)) {
            postDownload(notifications, intent.getIntExtra(EXTRA_PROGRESS, 0))
        } else if (intent.getStringExtra(EXTRA_MARKER) != null) {
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Fixtures", NotificationManager.IMPORTANCE_DEFAULT))
            notifications.notify(
                MARKER_ID,
                Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Kestrel test ${intent.getStringExtra(EXTRA_MARKER)}")
                    // The marker is in the body too, so that a reply that reads the body passes (plan 6B-basefix T4).
                    .setContentText("A reminder about ${intent.getStringExtra(EXTRA_MARKER)}.")
                    .build(),
            )
        } else if (intent.getBooleanExtra(EXTRA_HEADS_UP, false)) {
            notifications.createNotificationChannel(NotificationChannel(HEADS_UP_CHANNEL, "Fixture alerts", NotificationManager.IMPORTANCE_HIGH))
            notifications.notify(
                HEADS_UP_ID,
                Notification.Builder(this, HEADS_UP_CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(HEADS_UP_TITLE)
                    .setContentText("Alert $MARKER")
                    .build(),
            )
        } else {
            // The default importance puts the notification into the shade without a heads-up.
            val channel = NotificationChannel(CHANNEL, "Fixtures", NotificationManager.IMPORTANCE_DEFAULT)
            notifications.createNotificationChannel(channel)
            val open = PendingIntent.getActivity(this, 0, Intent(this, CommandsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val icon = Icon.createWithResource(this, android.R.drawable.ic_menu_send)
            notifications.notify(
                ID,
                Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(TITLE)
                    .setContentText(TEXT)
                    .setStyle(Notification.BigTextStyle().bigText(LONG_TEXT))
                    .setContentIntent(open)
                    .addAction(Notification.Action.Builder(icon, "Mark done", open).build())
                    .build(),
            )
        }
        finish()
    }

    // A new message has the time of its post, and an old one keeps the time that the notification in the shade has for it.
    private fun postChat(notifications: NotificationManager, chat: String) {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Fixtures", NotificationManager.IMPORTANCE_DEFAULT))
        val old = notifications.activeNotifications.firstOrNull { it.id == CHAT_ID }?.notification?.extras?.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable::class.java)
            ?.let { Notification.MessagingStyle.Message.getMessagesFromBundleArray(it) }.orEmpty()
        val style = Notification.MessagingStyle(Person.Builder().setName("You").build())
        chat.split('|').forEachIndexed { index, message ->
            val sender = message.substringBefore(':').takeIf { it.isNotEmpty() }?.let { Person.Builder().setName(it).build() }
            style.addMessage(message.substringAfter(':'), old.getOrNull(index)?.timestamp ?: System.currentTimeMillis(), sender)
        }
        notifications.notify(CHAT_ID, Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_email).setStyle(style).build())
    }

    private fun postDownload(notifications: NotificationManager, percent: Int) {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Fixtures", NotificationManager.IMPORTANCE_DEFAULT))
        val file = intent.getStringExtra(EXTRA_MARKER) ?: "report"
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("$file.pdf")
        if (percent < DONE) builder.setProgress(DONE, percent, false).setOngoing(true).setContentText("$percent %") else builder.setContentText("Download complete")
        notifications.notify(DOWNLOAD_ID, builder.build())
    }

    companion object {
        const val EXTRA_CANCEL = "cancel"
        const val EXTRA_HEADS_UP = "headsUp"
        const val EXTRA_MARKER = "marker"
        const val EXTRA_CHAT = "chat"
        const val EXTRA_PROGRESS = "progress"
        private const val MARKER_ID = 3
        private const val CHAT_ID = 4
        private const val DOWNLOAD_ID = 5
        private const val DONE = 100
        const val TITLE = "Fixture reminder"
        const val HEADS_UP_TITLE = "Fixture alert"
        const val MARKER = "KX4711"
        private const val ID = 1
        private const val HEADS_UP_ID = 2
        private const val CHANNEL = "fixtures"
        private const val HEADS_UP_CHANNEL = "fixture-alerts"
        private const val TEXT = "The first line of a long text."
        private val LONG_TEXT = (1..6).joinToString("\n") { "Line $it of a long text, which the expanded notification shows." }
    }
}
