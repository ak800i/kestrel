package dev.kestrel.app.listen

import dev.kestrel.voice.NativeMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * The native memory of Kestrel's closed speech engines (design spec, section 8.5). The engines free their models when
 * they close, but the native allocator keeps the freed pages, so after each close of engines, the voice session's when a
 * start ends, Kestrel's own voice's at each unload and the voice of "Try it", [enginesClosed] asks the allocator through
 * [purge] to return them to the system, on [context]. A failure, also a native library that does not load, costs only
 * that memory: [report] gets it, and the caller goes on. [purgeAfterClose] is true in every new process; only the debug
 * hook voice-memory sets it, for its process, so that a measurement can compare the memory that the closes keep without
 * the purge with the memory after one purge ([purgeNow]). No code of a release build writes it.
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
            withContext(context) { purge() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(RELEASING, e)
        } catch (e: LinkageError) {
            report(RELEASING, e)
        }
    }

    /** One purge now, whatever [purgeAfterClose] says, for the debug hook voice-memory: which purge the allocator took. */
    suspend fun purgeNow(): NativeMemory.Purge = withContext(context) { purge() }

    private companion object {
        const val RELEASING = "Releasing the engines' memory"
    }
}
