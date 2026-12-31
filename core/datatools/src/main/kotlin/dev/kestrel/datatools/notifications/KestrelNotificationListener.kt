package dev.kestrel.datatools.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Parcelable
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.NotificationWanted
import dev.kestrel.agent.port.NotificationWatch
import dev.kestrel.agent.port.TimerNotice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Kestrel's notification listener, which `list_notifications` reads (design D9 of sub-project 5) and a task's wait watches
 * ([watch]; main spec 11.7). Android binds it only after the owner gives notification access, and Kestrel reads it only
 * after [onListenerConnected]. It logs nothing and, while no task waits, keeps nothing and looks at nothing that arrives:
 * each read takes the notifications that are active at that moment.
 */
class KestrelNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
        disconnectedAt = null
        state.value = true
        // Android had it disconnected for a while: what arrived meanwhile is active now.
        if (watches.isNotEmpty()) facts().forEach(::arrived)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (watches.isNotEmpty() && !summary(sbn)) arrived(facts(sbn))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) = watches.forEach { it.removed(sbn.key) }

    override fun onListenerDisconnected() = forget()

    override fun onDestroy() {
        forget()
        super.onDestroy()
    }

    private fun forget() {
        if (instance === this) {
            instance = null
            disconnectedAt = SystemClock.elapsedRealtime()
            state.value = false
            if (!hasAccess(this)) watches.forEach { it.accessLost() }
        }
    }

    private fun arrived(facts: NotificationFacts) = watches.forEach { it.posted(facts) }

    private fun summary(sbn: StatusBarNotification): Boolean = sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

    internal fun timerNotices(packageName: String): List<TimerNotice>? {
        val active = activeNotifications ?: return null
        if (instance !== this) return null
        return active.filter { it.packageName == packageName && it.user == Process.myUserHandle() }.map { sbn ->
            val notice = sbn.notification
            if (summary(sbn)) return@map TimerNotice(sbn.key, sbn.postTime, null)
            val countdown = notice.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && notice.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
            TimerNotice(sbn.key, sbn.postTime, notice.`when`.takeIf { countdown }, notice.sortKey)
        }
    }

    /** The active notifications without group summaries, which repeat their children. Off the main thread. */
    internal fun facts(): List<NotificationFacts> {
        val active = try {
            activeNotifications.orEmpty()
        } catch (e: SecurityException) {
            // Android disconnected the listener between the check and the read.
            return emptyList()
        }
        return active.filterNot(::summary).map(::facts)
    }

    private fun facts(sbn: StatusBarNotification): NotificationFacts {
        val extras = sbn.notification.extras
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable::class.java)
            ?.let { Notification.MessagingStyle.Message.getMessagesFromBundleArray(it) }
            .orEmpty()
            .map { NotificationMessage(it.senderPerson?.name?.toString(), it.text?.toString(), it.timestamp) }
        return NotificationFacts(
            packageName = sbn.packageName,
            appLabel = label(sbn.packageName),
            postTime = sbn.postTime,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            messages = messages,
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map { it.toString() }.orEmpty(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            key = sbn.key,
            time = sbn.notification.`when`,
            ongoing = sbn.isOngoing || extras.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 || extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE),
        )
    }

    private fun label(packageName: String): String? = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    companion object {
        @Volatile
        internal var instance: KestrelNotificationListener? = null
            private set

        private val state = MutableStateFlow(false)

        /** Since when Android has the listener disconnected, by the clock since the boot; null while it is connected. */
        @Volatile
        internal var disconnectedAt: Long? = null
            private set

        // The watches of the tasks that wait; a set that an arrival can walk while one is added or closed.
        private val watches = CopyOnWriteArraySet<ListenerWatch>()

        /**
         * Watches the notifications of [listener] for one that fits [wanted], without those of the apps that are [closed] to
         * Kestrel; [line] makes the line that the task reads. Off the main thread. The second read finds what arrived
         * between the first one and the watch's own start.
         */
        internal fun watch(listener: KestrelNotificationListener, wanted: NotificationWanted, closed: (String) -> Boolean, line: (NotificationFacts) -> DataLine): NotificationWatch {
            val began = System.currentTimeMillis()
            val watch = ListenerWatch(NotificationNews(listener.facts(), wanted, began, closed), line, SystemClock::elapsedRealtime) { watches -= it }
            watches += watch
            listener.facts().forEach(watch::posted)
            return watch
        }

        /** True while Android has the listener connected. */
        val connected: StateFlow<Boolean> = state.asStateFlow()

        fun component(context: Context): ComponentName = ComponentName(context, KestrelNotificationListener::class.java)

        /** Whether the owner gave Kestrel notification access. */
        fun hasAccess(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))

        /** Android's page of notification access for Kestrel's listener, from which the owner turns it on. */
        fun accessSettings(context: Context): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
