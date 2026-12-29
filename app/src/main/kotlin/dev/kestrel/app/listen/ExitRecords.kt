package dev.kestrel.app.listen

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.kestrel.app.update.UpdateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** How a process of Kestrel's ended, as far as the restore needs to know (design spec, section 8.5). */
internal enum class ExitReason {
    /**
     * The owner stopped Kestrel: a force stop, "Stop app", Stop in "Active apps" or removing it from Recents (prototype P2,
     * and the documentation of Android's Task Manager). Listening stays off, and a restored goal ends as "stop" ends it
     * (plan 7E).
     */
    OWNER_STOPPED,

    /**
     * On Android 13, a stop within [UPDATE_MARGIN_MILLIS] of Kestrel's last install or update, before or after it, which
     * Android 13 records with the same reason as an update (plan 7E). Listening stays off, as after the owner's stop, and a
     * restored goal is held and asks "Continue the task?". An update that the owner started in Kestrel is [UPDATED] there too.
     */
    UNCLEAR_STOP,

    /**
     * Kestrel crashed, in its own code or in a native library, or Android ended it because it stopped answering (an ANR),
     * which a new start soon after a restore could repeat.
     */
    CRASH,

    /**
     * An update of Kestrel ended it, as Android 14 and later say, or on Android 13 as Kestrel knows of its own update (D57).
     * Listening and a goal come back as after [OTHER], and Kestrel says when something did not.
     */
    UPDATED,

    /** Anything else, such as a low-memory kill. */
    OTHER,
}

/** The end of a process of Kestrel's: [reason], at [timestamp] in wall-clock milliseconds. */
internal data class ExitRecord(val reason: ExitReason, val timestamp: Long)

/** The [record] of the process [name], such as `dev.kestrel:reader`. */
internal data class ProcessEnd(val name: String, val record: ExitRecord)

/**
 * The newest of [ends], which come newest first, of Kestrel's main process, which has the app's [packageName] as its name.
 * Another process of Kestrel's, such as the page reader's, ends while Kestrel goes on, so its end says nothing.
 */
internal fun newestOf(ends: List<ProcessEnd>, packageName: String): ExitRecord? = ends.firstOrNull { it.name == packageName }?.record

/** Reads Android's records of how Kestrel's processes ended. */
internal fun interface ExitRecords {
    /** The newest record, or null when Android has none. A reboot leaves no record of its own. */
    suspend fun newest(): ExitRecord?
}

/**
 * How Kestrel's previous process ended, read from [exits] once per process: listening's restore, the conversation's restore
 * and the check of the accessibility service all [get] the same reading, whenever each of them asks, so that one record
 * has one reading (section 8.5; plan 7E). When Android cannot give its record, [report] gets the failure once and every
 * reader goes on as without a record.
 */
internal class PreviousExit(private val exits: ExitRecords, private val report: (String, Throwable) -> Unit) {
    private val reading = Mutex()

    // Set once the reading has ended; a reading that was cancelled is not one, so the next reader reads.
    private var read: Reading? = null

    suspend fun get(): ExitRecord? = reading.withLock { (read ?: Reading(newest()).also { read = it }).record }

    /** Starts each of [uses] in a coroutine of its own in [scope], with the reading, so that a failure of one never cancels another. */
    fun launchEach(scope: CoroutineScope, vararg uses: suspend (ExitRecord?) -> Unit) {
        for (use in uses) scope.launch { use(get()) }
    }

    private suspend fun newest(): ExitRecord? = try {
        exits.newest()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report("Reading how Kestrel's last process ended", e)
        null
    }

    private class Reading(val record: ExitRecord?)
}

/**
 * Reads `ActivityManager.getHistoricalProcessExitReasons()` on [Dispatchers.IO], with the time of Kestrel's last install or
 * update, which tells the owner's stop from an update on Android 13. It reads only the reason and the times, never the
 * record's description, which can hold the text of an exception (section 13.5). Only [PreviousExit] reads it (plan 7E).
 * [updates] holds the version code of the APK that Kestrel's own update gave to Android's installer (D57). It explains only
 * the end before the first start of that version, so that start uses it up: a later stop is the owner's.
 */
internal class AndroidExitRecords(
    private val context: Context,
    private val updates: UpdateStore,
    private val sdk: Int = Build.VERSION.SDK_INT,
) : ExitRecords {
    override suspend fun newest(): ExitRecord? = withContext(Dispatchers.IO) {
        val kestrel = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        val ownUpdate = updates.setting.first().installing == kestrel.longVersionCode
        if (ownUpdate) updates.change { it.copy(installing = null) }
        // All of them, because Android has no records of one process alone.
        val ends = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 0).map {
            ProcessEnd(it.processName, ExitRecord(exitReasonOf(it.reason, it.timestamp, sdk, kestrel.lastUpdateTime, ownUpdate), it.timestamp))
        }
        newestOf(ends, context.packageName)
    }
}

/** ApplicationExitInfo.REASON_PACKAGE_UPDATED, which Android has since 14. */
private const val REASON_PACKAGE_UPDATED = 16

/** How near Kestrel's last install or update, before or after it, a stop on Android 13 cannot be told from the update. */
internal const val UPDATE_MARGIN_MILLIS = 60_000L

/**
 * What an [ApplicationExitInfo]'s reason [reason], one of its `REASON_*` values, at [timestamp] means for the restores
 * (section 8.5; plan 7E), on Android [sdk], with the time of Kestrel's last install or update [updatedAt]. From Android 14
 * an update has a reason of its own. Android 13 gives an update REASON_USER_REQUESTED, and takes the update's time a few
 * seconds before or after its kill, so there a stop within [UPDATE_MARGIN_MILLIS] of the update, on either side, is
 * [ExitReason.UNCLEAR_STOP], unless the installed Kestrel is the one that its own update gave to the installer ([ownUpdate]).
 */
internal fun exitReasonOf(reason: Int, timestamp: Long, sdk: Int, updatedAt: Long, ownUpdate: Boolean): ExitReason = when (reason) {
    // A force stop, "Stop app", Stop in "Active apps" and removing Kestrel from Recents (prototype P2). REASON_USER_STOPPED
    // is not the owner's: Android stopped the user profile that the process ran in.
    ApplicationExitInfo.REASON_USER_REQUESTED ->
        if (sdk < Build.VERSION_CODES.UPSIDE_DOWN_CAKE && abs(updatedAt - timestamp) <= UPDATE_MARGIN_MILLIS) {
            if (ownUpdate) ExitReason.UPDATED else ExitReason.UNCLEAR_STOP
        } else {
            ExitReason.OWNER_STOPPED
        }
    ApplicationExitInfo.REASON_CRASH,
    ApplicationExitInfo.REASON_CRASH_NATIVE,
    ApplicationExitInfo.REASON_ANR,
    -> ExitReason.CRASH
    REASON_PACKAGE_UPDATED -> ExitReason.UPDATED
    else -> ExitReason.OTHER
}
