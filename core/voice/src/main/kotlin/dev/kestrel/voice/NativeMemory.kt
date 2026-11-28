package dev.kestrel.voice

import android.os.Build

/**
 * Kestrel's own native library, `libkestrel_memory.so` (design spec, sections 8.5 and 17): it asks the native allocator
 * to return the memory of freed allocations to the system, as after the speech engines closed. The library loads at the
 * first [purge], so that the JVM's unit tests, which never call it, need no native code.
 */
object NativeMemory {
    /** Which purge the allocator took: [ALL] (`M_PURGE_ALL`, API 34 and later), [PURGE] (`M_PURGE`), or none. */
    enum class Purge { ALL, PURGE, REFUSED }

    /**
     * Purges the allocator now, with `M_PURGE_ALL` from API 34 on and `M_PURGE` below, the strongest purge that each
     * allocator knows. It can take tens of milliseconds, so call it off the main thread. Throws [UnsatisfiedLinkError]
     * when the library cannot load.
     */
    fun purge(): Purge {
        // Android loads a library once per process; a later call returns at once.
        System.loadLibrary(LIBRARY)
        val option = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) M_PURGE_ALL else M_PURGE
        return when {
            nativePurge(option) != 1 -> Purge.REFUSED
            option == M_PURGE_ALL -> Purge.ALL
            else -> Purge.PURGE
        }
    }

    @JvmStatic
    private external fun nativePurge(option: Int): Int

    private const val LIBRARY = "kestrel_memory"

    // bionic's malloc.h: M_PURGE since API 28, M_PURGE_ALL since API 34.
    private const val M_PURGE = -101
    private const val M_PURGE_ALL = -104
}
