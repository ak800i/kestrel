package dev.kestrel.app.listen

import dev.kestrel.voice.NativeMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * The native memory of Kestrel's closed speech engines (design spec, section 8.5). The engines free their models when
 * they close, but the native allocator keeps the freed pages, so after each close of engines, the voice session's when a
 * start ends, Kestrel's own voice's at each unload, the voice of "Try it" and those of the debug hooks, [enginesClosed]
 * asks the allocator through [purge] to return them to the system, on [context]. An owner of engines that loads and closes
 * them within one call, as "Try it" and the debug hooks do, runs that call through [releasing], so that the purge follows
 * it also after a load that failed or a cancelled caller; a debug hook that keeps the engines it loads runs the load
 * through [loading], which purges only after a load that failed, and closes them later through [releasing]. A failure, also a native library that does not load, or an
 * allocator that refuses the purge ([PurgeRefusedException]), costs only that memory: [report] gets it, and the caller
 * goes on. [purgeAfterClose] is true in every new process; only the debug hook voice-memory sets it, for its process, so
 * that a measurement can compare the memory that the closes keep without the purge with the memory after one purge
 * ([purgeNow]). No code of a release build writes it.
 */
internal class EngineMemory(
    private val purge: () -> NativeMemory.Purge,
    private val context: CoroutineContext,
    private val report: (String, Throwable) -> Unit,
) {
    @Volatile
    var purgeAfterClose = true

    /** Speech engines have closed: their memory goes back to the system, unless [purgeAfterClose] is off. */
    suspend fun enginesClosed() {
        if (!purgeAfterClose) return
        try {
            if (withContext(context) { purge() } == NativeMemory.Purge.REFUSED) report(RELEASING, PurgeRefusedException())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(RELEASING, e)
        } catch (e: LinkageError) {
            report(RELEASING, e)
        }
    }

    /**
     * Runs [block], which closes speech engines, or loads them and closes them before it returns, and then [enginesClosed],
     * also when [block] fails or the caller is cancelled, which does not stop the purge. A block never returns an engine
     * open: a load whose engines stay open runs through [loading].
     */
    suspend fun <T> releasing(block: suspend () -> T): T = try {
        block()
    } finally {
        withContext(NonCancellable) { enginesClosed() }
    }

    /**
     * Runs [load], which loads speech engines that the caller keeps open, and which closes those that it loaded when it
     * fails. Only when [load] fails or the caller is cancelled does [enginesClosed] follow; the engines of a load that
     * succeeded close later, through [releasing].
     */
    suspend fun <T> loading(load: suspend () -> T): T = try {
        load()
    } catch (e: Throwable) {
        withContext(NonCancellable) { enginesClosed() }
        throw e
    }

    /** One purge now, whatever [purgeAfterClose] says, for the debug hook voice-memory: which purge the allocator took. */
    suspend fun purgeNow(): NativeMemory.Purge = withContext(context) { purge() }

    private companion object {
        const val RELEASING = "Releasing the engines' memory"
    }
}

/**
 * The native allocator refused the purge ([NativeMemory.Purge.REFUSED]), so the closed engines' memory stays with
 * Kestrel's process. Without a message: Kestrel logs a failure by its class (design spec, section 13.5).
 */
internal class PurgeRefusedException : Exception()
