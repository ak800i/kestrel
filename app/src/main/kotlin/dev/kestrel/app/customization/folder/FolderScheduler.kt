package dev.kestrel.app.customization.folder

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * When the owner's folder is scanned (spec 22.4.3; D52; plan 8D): when Kestrel starts ([start]), when the conversation
 * screen or the Customizations screen comes to the front ([watch], [shown]), every [period] while one of them is in front,
 * and after each change of the store that may publish ([changed]). Requests coalesce: while a sync runs, any number of
 * them make one more. Each [sync] runs in [scope], off the main thread, never in a command's way; a failure is reported
 * by its class and ends nothing.
 */
internal class FolderScheduler(
    private val scope: CoroutineScope,
    private val sync: suspend () -> Unit,
    private val report: (String, Throwable) -> Unit,
    private val period: Duration = 1.minutes,
) {
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private var inFront = 0
    private var timer: Job? = null

    fun start() {
        scope.launch {
            for (request in requests) {
                // A request that came after this one was handed over, and before the sync starts, is covered by it.
                requests.tryReceive()
                try {
                    sync()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report(WHAT, e)
                }
            }
        }
        changed()
    }

    fun changed() {
        requests.trySend(Unit)
    }

    @Synchronized
    fun shown() {
        inFront++
        changed()
        if (timer == null) {
            timer = scope.launch {
                while (true) {
                    delay(period)
                    changed()
                }
            }
        }
    }

    @Synchronized
    fun hidden() {
        inFront = (inFront - 1).coerceAtLeast(0)
        if (inFront == 0) {
            timer?.cancel()
            timer = null
        }
    }

    /** Makes [lifecycle]'s screen count as in front while it is started. */
    fun watch(lifecycle: Lifecycle) {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = shown()

                override fun onStop(owner: LifecycleOwner) = hidden()
            },
        )
    }

    override fun toString(): String = "FolderScheduler(inFront=$inFront)"

    private companion object {
        const val WHAT = "The scan of Kestrel's folder"
    }
}
