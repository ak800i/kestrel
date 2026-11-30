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
import dev.kestrel.commands.WorkProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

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
 * profile from Secure Folder or a clone profile, so it reads only the owner's profile there. It reads them once at
 * [start] and again after each change of the packages or the work profile, on [Dispatchers.IO], so that neither the
 * routing of the instant commands nor the command itself asks Android at each utterance, and both read the same list.
 * [report] logs a failure by its classes only (section 13.5).
 */
internal class LauncherCatalog(
    private val context: Context,
    private val scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit,
) {
    private val launcher: LauncherApps? = context.getSystemService(LauncherApps::class.java)
    private val read = MutableStateFlow<InstalledApps<LaunchableApp>?>(null)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val started = AtomicBoolean()

    /** The apps as Kestrel read them last, or null before the first read. */
    val installed: StateFlow<InstalledApps<LaunchableApp>?> = read.asStateFlow()

    /** The apps, once they have been read; it starts the reads when nothing has started them yet. */
    suspend fun current(): InstalledApps<LaunchableApp> {
        start()
        return read.filterNotNull().first()
    }

    /** Reads the apps now and after each change. Only the first call starts; any thread may call it. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        changes.trySend(Unit)
        launcher?.registerCallback(packageChanges, Handler(Looper.getMainLooper()))
        // Android sends these to the owner's profile when a work profile comes, goes, is paused or resumes.
        val profiles = IntentFilter().apply { PROFILE_CHANGES.forEach(::addAction) }
        context.registerReceiver(profileChanges, profiles, Context.RECEIVER_NOT_EXPORTED)
        scope.launch(Dispatchers.IO) {
            for (change in changes) {
                try {
                    read.value = readApps()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The last list stays.
                    report("Reading the launcher's apps", e)
                }
            }
        }
    }

    private val packageChanges = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String?, user: UserHandle?) = changed()

        override fun onPackageAdded(packageName: String?, user: UserHandle?) = changed()

        override fun onPackageChanged(packageName: String?, user: UserHandle?) = changed()

        override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = changed()

        override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = changed()
    }

    private val profileChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = changed()
    }

    private fun changed() {
        changes.trySend(Unit)
    }

    private fun readApps(): InstalledApps<LaunchableApp> {
        val launcher = launcher ?: return InstalledApps(emptyList(), WorkProfile.ABSENT)
        val owner = Process.myUserHandle()
        val own = apps(launcher, owner, isWork = false)
        if (Build.VERSION.SDK_INT < WORK_PROFILE_API) return InstalledApps(own, WorkProfile.UNSUPPORTED)
        val work = workProfile(launcher, owner) ?: return InstalledApps(own, WorkProfile.ABSENT)
        return InstalledApps(own + apps(launcher, work, isWork = true), WorkProfile.PRESENT)
    }

    private fun apps(launcher: LauncherApps, user: UserHandle, isWork: Boolean): List<LaunchableApp> = try {
        launcher.getActivityList(null, user).map { LaunchableApp(it.label.toString(), it.componentName, user, isWork) }
    } catch (e: SecurityException) {
        // Only the class, never a message (section 13.5).
        report("Listing the apps of a profile", e)
        emptyList()
    }

    // A profile whose type is the managed profile; never Secure Folder, a clone profile or the private space. A profile
    // that Android refuses to describe counts as no work profile.
    @RequiresApi(WORK_PROFILE_API)
    private fun workProfile(launcher: LauncherApps, owner: UserHandle): UserHandle? = launcher.profiles.firstOrNull { user ->
        user != owner && try {
            launcher.getLauncherUserInfo(user)?.userType == MANAGED_PROFILE
        } catch (e: SecurityException) {
            report("Reading a profile's type", e)
            false
        }
    }

    override fun toString() = "LauncherCatalog(${read.value})"

    private companion object {
        // LauncherApps.getLauncherUserInfo and its user types arrived with Android 15.
        const val WORK_PROFILE_API = 35
        const val MANAGED_PROFILE = "android.os.usertype.profile.MANAGED"

        val PROFILE_CHANGES = listOf(
            Intent.ACTION_MANAGED_PROFILE_ADDED,
            Intent.ACTION_MANAGED_PROFILE_REMOVED,
            Intent.ACTION_MANAGED_PROFILE_AVAILABLE,
            Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE,
            Intent.ACTION_MANAGED_PROFILE_UNLOCKED,
        )
    }
}
