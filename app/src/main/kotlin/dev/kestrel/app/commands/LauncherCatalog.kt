package dev.kestrel.app.commands

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import androidx.annotation.RequiresApi
import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
/** An app that the launcher shows, in the owner's profile or the work profile. Its text form never shows its name. */
internal data class LaunchableApp(
    override val label: String,
    val component: ComponentName,
    val user: UserHandle,
    override val work: Boolean,
) : InstalledApp {
    override fun toString() = "LaunchableApp(label of ${label.length} characters, work=$work)"
}

/**
 * The launcher's apps that "open X" chooses from (design spec, section 9.5, and Appendix A; research r21): those of the
 * owner's profile and, on Android 15 and later, those of a work profile. On Android 13 and 14 Kestrel cannot tell a work
 * profile from Secure Folder or a clone profile, so it reads only the owner's profile there. While Kestrel is on
 * ([watch]), it reads them at the start and again after each change of the packages, the work profile or the phone's
 * language, which renames apps, on [Dispatchers.IO] through [AppCatalog], so that neither the routing of the instant
 * commands nor the command itself asks Android at each utterance, and both read the same list. [report] logs a failure
 * by its classes only (section 13.5).
 */
internal class LauncherCatalog(
    private val context: Context,
    scope: CoroutineScope,
    report: (String, Throwable) -> Unit,
) {
    private val launcher: LauncherApps? = context.getSystemService(LauncherApps::class.java)
    private val catalog = AppCatalog(scope, Dispatchers.IO, LauncherSource(launcher, report), report)
    private val lock = Any()
    private var watching = false

    /** The apps as Kestrel read them last, or null while it has none. */
    val installed: StateFlow<InstalledApps<LaunchableApp>?> get() = catalog.installed

    /** The apps, read now when there are none yet ([AppCatalog.current]). */
    suspend fun current(): InstalledApps<LaunchableApp>? = catalog.current()

    /** Watches the changes while Kestrel is [on], and reads the apps at each start. Any thread may call it. */
    fun watch(on: Boolean) = synchronized(lock) {
        if (on == watching) return@synchronized
        watching = on
        if (on) {
            launcher?.registerCallback(packageChanges, Handler(Looper.getMainLooper()))
            // Android sends these to the owner's profile when a work profile comes, goes, is paused or resumes, and when
            // the language changes.
            val filter = IntentFilter().apply { BROADCASTS.forEach(::addAction) }
            context.registerReceiver(broadcasts, filter, Context.RECEIVER_NOT_EXPORTED)
            catalog.reread()
        } else {
            launcher?.unregisterCallback(packageChanges)
            context.unregisterReceiver(broadcasts)
        }
    }

    private val packageChanges = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String?, user: UserHandle?) = catalog.reread()

        override fun onPackageAdded(packageName: String?, user: UserHandle?) = catalog.reread()

        override fun onPackageChanged(packageName: String?, user: UserHandle?) = catalog.reread()

        override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = catalog.reread()

        override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = catalog.reread()
    }

    private val broadcasts = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = catalog.reread()
    }

    override fun toString() = "LauncherCatalog($catalog, watching=$watching)"

    private companion object {
        val BROADCASTS = listOf(
            Intent.ACTION_MANAGED_PROFILE_ADDED,
            Intent.ACTION_MANAGED_PROFILE_REMOVED,
            Intent.ACTION_MANAGED_PROFILE_AVAILABLE,
            Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE,
            Intent.ACTION_MANAGED_PROFILE_UNLOCKED,
            Intent.ACTION_LOCALE_CHANGED,
        )
    }
}

/** The launcher API's apps; without the launcher service, Android lists none, and every read fails. */
private class LauncherSource(
    private val launcher: LauncherApps?,
    private val report: (String, Throwable) -> Unit,
) : AppSource<LaunchableApp> {
    private val owner: UserHandle = Process.myUserHandle()

    override fun ownerApps(): List<LaunchableApp> = apps(checkNotNull(launcher) { "No launcher service" }, owner, isWork = false)

    override fun workProfile(): WorkSource<LaunchableApp> {
        val launcher = checkNotNull(launcher) { "No launcher service" }
        if (Build.VERSION.SDK_INT < WORK_PROFILE_API) return WorkSource.Unsupported
        val work = workProfile(launcher) ?: return WorkSource.Absent
        return WorkSource.Present { apps(launcher, work, isWork = true) }
    }

    private fun apps(launcher: LauncherApps, user: UserHandle, isWork: Boolean): List<LaunchableApp> =
        launcher.getActivityList(null, user).map { LaunchableApp(it.label.toString(), it.componentName, user, isWork) }

    // A profile whose type is the managed profile; never Secure Folder, a clone profile or the private space. A profile
    // that Android refuses to describe is no work profile, as Secure Folder may be.
    @RequiresApi(WORK_PROFILE_API)
    private fun workProfile(launcher: LauncherApps): UserHandle? = launcher.profiles.firstOrNull { user ->
        user != owner && try {
            launcher.getLauncherUserInfo(user)?.userType == MANAGED_PROFILE
        } catch (e: SecurityException) {
            report("Reading a profile's type", e)
            false
        }
    }

    private companion object {
        // LauncherApps.getLauncherUserInfo and its user types arrived with Android 15.
        const val WORK_PROFILE_API = 35
        const val MANAGED_PROFILE = "android.os.usertype.profile.MANAGED"
    }
}
