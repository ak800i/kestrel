package dev.kestrel.app

import android.app.Application
import android.content.Context
import dev.kestrel.app.conversation.processEndOf
import dev.kestrel.privacy.logs.MainThreadErrors
import dev.kestrel.privacy.logs.MessageFreeCrashHandler
import kotlinx.coroutines.launch

open class KestrelApplication : Application() {
    lateinit var graph: AppGraph
        private set

    // Here rather than in onCreate(), because Android starts the app's content providers between the two.
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Thread.getDefaultUncaughtExceptionHandler()?.let { Thread.setDefaultUncaughtExceptionHandler(MessageFreeCrashHandler(it)) }
        MainThreadErrors.install()
    }

    /** Whether this process built [graph]: never in an [ProcessRole.AUXILIARY] process (plan 8F, Task 10). */
    val hasGraph: Boolean get() = ::graph.isInitialized

    override fun onCreate() {
        super.onCreate()
        // Plan 8F, Task 10 (review round 2, N1): an auxiliary process, such as the debug builds' conversion-death harness,
        // builds no graph, so it never opens the owner's storage, converts or restores his data, or runs the debug startup.
        if (ProcessRole.of(Application.getProcessName(), packageName) == ProcessRole.AUXILIARY) return
        graph = AppGraph(this)
        graphBuilt(graph)
        // Each from the one reading of how the last process ended, and each on its own, so that a failed restore never
        // takes the accessibility notice with it.
        graph.previousExit.launchEach(
            graph.scope,
            { exit -> graph.unboundServiceCheck.afterStart(exit) },
            { exit -> graph.listeningAfterUpdate.afterStart(exit) },
            // Spec 22.5.6 (plan 8E): the old memory moves into the store before the restore, so before any input, and only
            // after the step that must precede it ([beforeConversion]); a conversion that may not run now waits for the
            // next start, and the restore still runs.
            { exit ->
                if (beforeConversion(graph)) graph.convertMemory()
                graph.conversations.restore(processEndOf(exit))
            },
        )
        graph.scope.launch { graph.logs.purgeExpired() }
        // A network entry that is still open from an earlier process is a request that Android ended with that process
        // (design spec, section 13.5); this process's own requests stay open until they end.
        graph.scope.launch { graph.logs.closeUnfinished() }
        graph.scope.launch { graph.keepPurgingConversations() }
        // Kestrel creates the folder for its models itself: on Android 17 it can read a folder that adb creates only
        // after a chmod (design spec, section 8.10).
        graph.scope.launch { graph.models.root.mkdirs() }
        // A share's zip that an earlier process left, when its share sheet did not return, goes after its hour (spec 22.3.8; plan 8C).
        graph.scope.launch { graph.customizationShares.sweep() }
        // A new version tells of itself once, and Kestrel looks for the next one once a day while it runs (D57).
        graph.scope.launch {
            graph.updates.atStart()
            graph.updates.keepChecking()
        }
        // The owner's folder is scanned when Kestrel starts (spec 22.4.3; plan 8D).
        graph.folderScheduler.start()
    }

    /**
     * Runs once in each process, after [graph] is built, before the conversation's first step and before onCreate starts
     * any work, so that what it installs sees every step of the conversation. The debug builds' application installs its hooks' process-wide rules here
     * (`DebugKestrelApplication`); a release build installs nothing.
     */
    protected open fun graphBuilt(graph: AppGraph) = Unit

    /**
     * Runs at every start right before the owner's old memory is converted (plan 8E), and answers whether the conversion
     * may run now. The debug builds' application takes plan 8C's owner canaries out of the old keys here, so that none is
     * converted into the owner's store (review I2 of Task 11); a release build has no canaries, and converts at once.
     */
    protected open suspend fun beforeConversion(graph: AppGraph): Boolean = true
}
