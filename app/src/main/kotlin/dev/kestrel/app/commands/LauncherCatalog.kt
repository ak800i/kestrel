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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
 * language, which renames apps, on [Dispatchers.IO], so that neither the routing of the instant commands nor the command
 * itself asks Android at each utterance, and both read the same list. A read that fails keeps the last list, or none:
 * an unknown list never stands for "no apps" (section 9.5); when only the work profile's apps fail, the owner's fresh
 * list is kept with the work profile's last ones. [report] logs a failure by its classes only (section 13.5).
 */
internal class LauncherCatalog(
    private val context: Context,
    scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit,
) {
    private val launcher: LauncherApps? = context.getSystemService(LauncherApps::class.java)
    private val read = MutableStateFlow<InstalledApps<LaunchableApp>?>(null)
    private val changes = Channel<Unit>(Channel.CONFLATED)

    // The number of reads that have ended, whether they gave a list or failed.
    private val ended = MutableStateFlow(0)
    private val lock = Any()
    private var watching = false

    init {
        scope.launch(Dispatchers.IO) {
            for (change in changes) {
                readApps()?.let { read.value = it }
                ended.value++
            }
        }
    }

    /** The apps as Kestrel read them last, or null while it has none. */
    val installed: StateFlow<InstalledApps<LaunchableApp>?> = read.asStateFlow()

    /**
     * The apps; without a list yet, it reads them now and waits until a read ends, for at most [READ_MILLIS], and gives
     * null when they stay unknown.
     */
    suspend fun current(): InstalledApps<LaunchableApp>? {
        read.value?.let { return it }
        val before = ended.value
        changes.trySend(Unit)
        withTimeoutOrNull(READ_MILLIS) { ended.first { it > before } }
        return read.value
    }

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
            changes.trySend(Unit)
        } else {
            launcher?.unregisterCallback(packageChanges)
            context.unregisterReceiver(broadcasts)
        }
    }

    private val packageChanges = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String?, user: UserHandle?) = changed()

        override fun onPackageAdded(packageName: String?, user: UserHandle?) = changed()

        override fun onPackageChanged(packageName: String?, user: UserHandle?) = changed()

        override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = changed()

        override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = changed()
    }

    private val broadcasts = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = changed()
    }

    private fun changed() {
        changes.trySend(Unit)
    }

    // Null when Android gives no list: no launcher service, or a profile that it refuses to list.
    private fun readApps(): InstalledApps<LaunchableApp>? = try {
        launcher?.let(::readApps)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Only the class, never a message (section 13.5).
        report("Reading the launcher's apps", e)
        null
    }

    private fun readApps(launcher: LauncherApps): InstalledApps<LaunchableApp> {
        val owner = Process.myUserHandle()
        val own = apps(launcher, owner, isWork = false)
        if (Build.VERSION.SDK_INT < WORK_PROFILE_API) return InstalledApps(own, WorkProfile.UNSUPPORTED)
        val work = workProfile(launcher, owner) ?: return InstalledApps(own, WorkProfile.ABSENT)
        val workApps = try {
            apps(launcher, work, isWork = true)
        } catch (e: Exception) {
            report("Reading the work profile's apps", e)
            read.value?.apps.orEmpty().filter { it.work }
        }
        return InstalledApps(own + workApps, WorkProfile.PRESENT)
    }

    private fun apps(launcher: LauncherApps, user: UserHandle, isWork: Boolean): List<LaunchableApp> =
        launcher.getActivityList(null, user).map { LaunchableApp(it.label.toString(), it.componentName, user, isWork) }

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

    override fun toString() = "LauncherCatalog(${read.value}, watching=$watching)"

    private companion object {
        // LauncherApps.getLauncherUserInfo and its user types arrived with Android 15.
        const val WORK_PROFILE_API = 35
        const val MANAGED_PROFILE = "android.os.usertype.profile.MANAGED"

        // A read takes about 0.1 s; a command that finds no list after this waits no longer.
        const val READ_MILLIS = 5_000L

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