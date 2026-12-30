package dev.kestrel.app.listen

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import dev.kestrel.app.KestrelNotification
import dev.kestrel.app.R

/** [SoundOffer] as a notification without a sound, which the owner can swipe away. Without the permission it shows nothing. */
internal class SoundOfferNotification(private val context: Context) : SoundOffer {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    override fun show() {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.settings_over_music), NotificationManager.IMPORTANCE_LOW),
        )
        val text = context.getString(R.string.over_music_offer_text)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(context.getString(R.string.over_music_offer_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(MediaSoundActivity.pending(context))
            .setAutoCancel(true)
            .build()
        notifications.notify(ID, notification)
    }

    override fun clear() = notifications.cancel(ID)

    companion object {
        internal val ID = KestrelNotification.OVER_MUSIC.id
        private const val CHANNEL = "over-music"
    }
}
