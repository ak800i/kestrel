package dev.kestrel.app.debug

import android.os.Bundle
import android.os.Debug
import dev.kestrel.app.AppGraph
import dev.kestrel.app.debug.TestHooks.HookError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The hook of the memory after Off (design spec, section 8.5), which listen-check.ps1's memory check and the A71's
 * measurement use. VOICE_MEMORY answers Kestrel's memory in MB: the process's PSS, its native heap's PSS (the Native Heap
 * row of 'dumpsys meminfo'), and the native heap's size and allocated part (that row's Heap Size and Heap Alloc), with
 * auto= saying whether Kestrel purges the allocator after each close of its speech engines. With --ez auto false or true,
 * that purge is off or on for this process from then on (a new process purges again); with --ez purge true, the values
 * come after one more purge through Kestrel's native library, and purged= says which purge the allocator took (all,
 * purge or refused). The answer holds only sizes and kinds.
 */
internal class MemoryHooks(private val graph: AppGraph) {
    suspend fun run(command: String, extras: Bundle): String = when (command) {
        "VOICE_MEMORY" -> memory(extras)
        else -> throw HookError("unknown command '$command'")
    }

    private suspend fun memory(extras: Bundle): String {
        val engines = graph.engineMemory
        if (extras.containsKey(EXTRA_AUTO)) engines.purgeAfterClose = extras.getBoolean(EXTRA_AUTO, true)
        val purged = if (extras.getBoolean(EXTRA_PURGE, false)) " purged=${purge()}" else ""
        val info = withContext(Dispatchers.IO) { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) } }
        return "pss=${info.totalPss / KB_PER_MB} nativePss=${info.nativePss / KB_PER_MB} " +
            "nativeHeap=${Debug.getNativeHeapSize() / BYTES_PER_MB} " +
            "nativeAllocated=${Debug.getNativeHeapAllocatedSize() / BYTES_PER_MB} " +
            "auto=${if (engines.purgeAfterClose) "on" else "off"}$purged"
    }

    private suspend fun purge(): String = try {
        graph.engineMemory.purgeNow().name.lowercase()
    } catch (e: LinkageError) {
        // Only the class, never a message (section 13.5).
        throw HookError("Kestrel's native library did not load (${e.javaClass.simpleName})")
    }

    companion object {
        val COMMANDS = setOf("VOICE_MEMORY")
        private const val EXTRA_PURGE = "purge"
        private const val EXTRA_AUTO = "auto"
        private const val KB_PER_MB = 1024
        private const val BYTES_PER_MB = 1024L * 1024
    }
}
