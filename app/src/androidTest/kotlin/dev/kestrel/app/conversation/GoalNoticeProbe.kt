package dev.kestrel.app.conversation

import android.app.Notification
import android.app.NotificationManager
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.goal.NoticePlace
import dev.kestrel.app.voice.VoiceTests

/** The goal service's notification as Android shows it, and its buttons, for the device tests of a goal. */
internal object GoalNoticeProbe {
    /** Its title, its text and its buttons' labels. */
    class Shown(val title: String?, val text: String?, val actions: List<String>)

    fun notification(place: NoticePlace = NoticePlace.SERVICE): Notification? =
        InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(NotificationManager::class.java)
            .activeNotifications.firstOrNull { it.id == place.id }?.notification

    fun shown(): Shown? = notification()?.let { notification ->
        Shown(
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            notification.actions.orEmpty().map { it.title.toString() },
        )
    }

    fun await(what: String, condition: (Shown) -> Boolean): Shown {
        var last: Shown? = null
        check(VoiceTests.waitUntil(15_000) { shown()?.also { last = it }?.let(condition) == true }) { "The goal notification did not show $what" }
        return checkNotNull(last)
    }

    /** Sends the button's PendingIntent, as SystemUI does when the owner taps it on an unlocked phone. */
    fun press(label: String) {
        checkNotNull(notification()).actions.single { it.title.toString() == label }.actionIntent.send()
    }
}
