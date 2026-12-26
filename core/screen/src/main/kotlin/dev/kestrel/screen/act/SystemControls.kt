package dev.kestrel.screen.act

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.MagnificationConfig
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.UserHandle
import android.view.accessibility.AccessibilityWindowInfo
import dev.kestrel.screen.read.LiveSnapshot
import dev.kestrel.screen.read.ScreenChangeTracker
import dev.kestrel.screen.read.SnapshotCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/**
 * Starts activities and system actions, switches to the previous app and pans the magnification (design spec, section
 * 9.3). Like [ScreenActions], it makes blocking binder calls on the caller's dispatcher, so callers run it on
 * `Dispatchers.IO`, and each action waits until the screen has been quiet afterwards, within the command's `QuietBudget`.
 */
class SystemControls(
    private val service: AccessibilityService,
    private val snapshots: SnapshotCache<LiveSnapshot>,
    private val tracker: ScreenChangeTracker,
) {
    /**
     * Starts [intent] from the accessibility service, which Android lets start activities from the background (prototype
     * P4), in a new task.
     */
    suspend fun start(intent: Intent): ActionResult = try {
        val sent = tracker.now()
        service.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        settled(ActionMethod.INTENT, sent)
    } catch (e: ActivityNotFoundException) {
        NO_ACTIVITY
    } catch (e: SecurityException) {
        REFUSED
    }

    /** Starts the launcher activity [component] of the profile [user], as the launcher would (research r21). */
    suspend fun openActivity(component: ComponentName, user: UserHandle): ActionResult {
        val launcher = service.getSystemService(LauncherApps::class.java) ?: return NO_ACTIVITY
        return try {
            val sent = tracker.now()
            launcher.startMainActivity(component, user, null, null)
            settled(ActionMethod.INTENT, sent)
        } catch (e: ActivityNotFoundException) {
            NO_ACTIVITY
        } catch (e: SecurityException) {
            REFUSED
        }
    }

    /**
     * Shows the app that was in front before the current one (research r24, prototype P4): two recent-apps actions 300 ms
     * apart, and then a wait of up to 3 s for an app window in front whose app is neither the one before, nor the app of
     * Android's recents component, whose overview shows in between, nor the home screen. Kestrel keeps no history of the
     * apps.
     */
    suspend fun previousApp(): ActionResult {
        val before = frontApp()
        val overview = setOfNotNull(recentsApp(), homeApp())
        val sent = tracker.now()
        if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) return RECENTS_REFUSED
        delay(RECENTS_GAP_MILLIS)
        if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) return RECENTS_REFUSED
        val switched = tracker.awaitCondition(SWITCH_MILLIS, POLL_MILLIS) { switchedTo(activeApp(), before, overview) }
        tracker.onScreenChanged()
        return if (switched) settled(ActionMethod.GLOBAL_ACTION, sent) else NOT_SWITCHED
    }

    /** Performs the system action [id], such as Circle to Search (500) where the launcher offers it (research r25). */
    suspend fun systemAction(id: Int): ActionResult {
        val sent = tracker.now()
        return if (service.performGlobalAction(id)) {
            settled(ActionMethod.GLOBAL_ACTION, sent)
        } else {
            ActionResult.Failed("Android refused the system action.")
        }
    }

    /**
     * Moves the centre of the magnified area by [dx] and [dy] pixels of the screen; Android keeps the magnified area on the
     * screen. Fails while the screen is not magnified.
     */
    suspend fun pan(dx: Int, dy: Int): ActionResult {
        val controller = service.magnificationController
        val config = controller.magnificationConfig
        if (config == null || config.scale <= 1f) return NOT_MAGNIFIED
        val moved = MagnificationConfig.Builder()
            .setMode(MagnificationConfig.MAGNIFICATION_MODE_FULLSCREEN)
            .setScale(config.scale)
            .setCenterX(config.centerX + dx)
            .setCenterY(config.centerY + dy)
            .build()
        // As in ScreenActions.zoom: Android sends no event for a move of the magnification, and its node cache keeps the
        // old positions, so Kestrel reports the change itself, before and after the wait.
        return changeMagnification(
            change = { controller.setMagnificationConfig(moved, false) },
            refused = ActionResult.Failed("Android refused to move the magnification."),
            tracker = tracker,
            settle = { sent -> settled(ActionMethod.MAGNIFICATION, sent) },
        ) {
            service.clearCache()
            tracker.onScreenChanged()
            snapshots.invalidate()
        }
    }

    /** The centre of the magnified area in screen pixels, or null while the screen is not magnified. */
    fun magnifiedCentre(): Pair<Float, Float>? =
        service.magnificationController.magnificationConfig?.takeIf { it.scale > 1f }?.let { it.centerX to it.centerY }

    /** The ids of the system actions that Android offers now, such as 14 for all apps. */
    fun systemActions(): Set<Int> = service.systemActions.mapTo(HashSet()) { it.id }

    /** The package of the app window that is in front, or null. Kestrel's own overlays are no app windows. */
    private fun activeApp(): String? =
        service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }?.root?.packageName?.toString()

    // The app in front: the active app window, or the top-most one while the shade or a system dialog is active, so that the
    // app under the shade does not count as the previous app.
    private fun frontApp(): String? {
        val apps = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        return (apps.firstOrNull { it.isActive } ?: apps.firstOrNull())?.root?.packageName?.toString()
    }

    // The manifest's <queries> lets Kestrel see the home app. A switch that ends on the home screen, as with a single task,
    // is no switch.
    private fun homeApp(): String? = service.packageManager
        .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName

    /**
     * The package of the app that shows the overview: Android's recents component, which stays the system launcher's even
     * when another launcher is the default home app or none is. Android names it only in a framework resource that has no
     * public ID, so a device test compares this with what the activity manager reports.
     */
    @SuppressLint("DiscouragedApi")
    fun recentsApp(): String? {
        val resources = Resources.getSystem()
        val id = resources.getIdentifier("config_recentsComponentName", "string", "android")
        if (id == 0) return null
        return try {
            recentsPackage(resources.getString(id))
        } catch (e: Resources.NotFoundException) {
            null
        }
    }

    // [sent]: the tracker's time right before the action went to Android.
    private suspend fun settled(method: ActionMethod, sent: Long): ActionResult {
        snapshots.awaitAfterAction(sent)
        return ActionResult.Done(method)
    }

    private companion object {
        const val RECENTS_GAP_MILLIS = 300L
        const val SWITCH_MILLIS = 3_000L
        const val POLL_MILLIS = 100L
        val NO_ACTIVITY = ActionResult.Failed("No app can open it.")
        val REFUSED = ActionResult.Failed("Android does not let Kestrel open it.")
        val RECENTS_REFUSED = ActionResult.Failed("Android refused the recent apps action.")
        val NOT_SWITCHED = ActionResult.Failed("No other app came to the front.")
        val NOT_MAGNIFIED = ActionResult.Failed("The screen is not magnified.")
    }
}

/** Whether the app window in front, [now], is another app than [before] and none of the [overview]'s apps. */
internal fun switchedTo(now: String?, before: String?, overview: Set<String>): Boolean = now != null && now != before && now !in overview

/** The package of a flattened component name such as "com.android.launcher3/.RecentsActivity", or null. */
internal fun recentsPackage(component: String?): String? = component?.substringBefore('/')?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Changes Android's magnification with [change] on the [main] thread and, when Android takes the change, reports it to
 * [tracker] as the screen's reaction, because Android sends no event for it, and waits with [settle], which gets the
 * tracker's time right before the change, so that the wait counts that report as the reaction and does not wait for
 * another. Android's node cache keeps the old positions, so [cleanup] then removes them. It runs also when the command is cancelled during the wait, or while the change
 * still runs on the main thread: `withContext` then drops the change's result, but Android has made the change. A cancel
 * before the change starts leaves the magnification as it was, so nothing needs cleaning then.
 */
internal suspend fun changeMagnification(
    change: () -> Boolean,
    refused: ActionResult,
    tracker: ScreenChangeTracker,
    settle: suspend (sent: Long) -> ActionResult,
    main: CoroutineContext = Dispatchers.Main,
    cleanup: () -> Unit,
): ActionResult {
    val changed = AtomicBoolean(false)
    try {
        val sent = tracker.now()
        withContext(main) { changed.set(change()) }
        if (!changed.get()) return refused
        tracker.onScreenChanged()
        return settle(sent)
    } finally {
        if (changed.get()) withContext(NonCancellable) { cleanup() }
    }
}
