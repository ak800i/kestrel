package dev.kestrel.app.commands

import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.WorkProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What Android gives for one read of the apps ([AppCatalog]). Each call may throw when Android refuses it. */
internal interface AppSource<A : InstalledApp> {
    /** The apps of the owner's profile. */
    fun ownerApps(): List<A>

    /** The work profile that "open work X" may use. */
    fun workProfile(): WorkSource<A>
}

/** The work profile of one read: none that Kestrel can use, or one whose [apps] it lists. */
internal sealed interface WorkSource<out A> {
    /** Android 13 and 14, where Kestrel cannot tell a work profile from Secure Folder or a clone profile. */
    data object Unsupported : WorkSource<Nothing>

    data object Absent : WorkSource<Nothing>

    class Present<A>(val apps: () -> List<A>) : WorkSource<A>
}

/**
 * The reads of the apps that "open X" chooses from (design spec, section 9.5), one at a time on [io], each after [reread].
 * A read that fails keeps the last list, or none, so that an unknown list never stands for "no apps". When only the work
 * profile fails, the owner's fresh list is kept with the work profile's last apps, or, without them, with the work
 * profile as [WorkProfile.UNREADABLE]. [report] logs a failure by its classes only (section 13.5).
 */
internal class AppCatalog<A : InstalledApp>(
    scope: CoroutineScope,
    io: CoroutineDispatcher,
    private val source: AppSource<A>,
    private val report: (String, Throwable) -> Unit,
) {
    private val read = MutableStateFlow<InstalledApps<A>?>(null)
    private val changes = Channel<Unit>(Channel.CONFLATED)

    // The number of reads that have ended, whether they gave a list or failed.
    private val ended = MutableStateFlow(0)

    init {
        scope.launch(io) {
            for (change in changes) {
                readApps()?.let { read.value = it }
                ended.value++
            }
        }
    }

    /** The apps as Kestrel read them last, or null while it has none. */
    val installed: StateFlow<InstalledApps<A>?> = read.asStateFlow()

    /** Reads the apps again; a read that is asked for while another waits joins it. Any thread may call it. */
    fun reread() {
        changes.trySend(Unit)
    }

    /**
     * The apps; without a list yet, it reads them now and waits until a read ends, for at most [READ_MILLIS], and gives
     * null when they stay unknown, as soon as a read fails.
     */
    suspend fun current(): InstalledApps<A>? {
        read.value?.let { return it }
        val before = ended.value
        reread()
        withTimeoutOrNull(READ_MILLIS) { ended.first { it > before } }
        return read.value
    }

    private fun readApps(): InstalledApps<A>? {
        val own = attempt("Reading the owner's apps") { source.ownerApps() } ?: return null
        val work = attempt("Reading the work profile") { source.workProfile() } ?: return lastWork(own)
        return when (work) {
            WorkSource.Unsupported -> InstalledApps(own, WorkProfile.UNSUPPORTED)
            WorkSource.Absent -> InstalledApps(own, WorkProfile.ABSENT)
            is WorkSource.Present -> attempt("Reading the work profile's apps") { work.apps() }
                ?.let { InstalledApps(own + it, WorkProfile.PRESENT) }
                ?: lastWork(own)
        }
    }

    // The owner's fresh apps with the work profile's last ones, which are unknown when no read gave them.
    private fun lastWork(own: List<A>): InstalledApps<A> {
        val last = read.value?.takeIf { it.workProfile == WorkProfile.PRESENT }
            ?: return InstalledApps(own, WorkProfile.UNREADABLE)
        return InstalledApps(own + last.apps.filter { it.work }, WorkProfile.PRESENT)
    }

    private fun <T> attempt(what: String, block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report(what, e)
        null
    }

    override fun toString() = "AppCatalog(${read.value})"

    companion object {
        /** A read takes about 0.1 s; a command that finds no list waits no longer than this. */
        const val READ_MILLIS = 5_000L
    }
}
