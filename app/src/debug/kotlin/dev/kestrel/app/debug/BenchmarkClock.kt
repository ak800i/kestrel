package dev.kestrel.app.debug

import android.os.SystemClock
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.privacy.network.NetworkTime

/**
 * The benchmark clock of a debug build on kestrel-aw (plan 9B, decision 8): the network time that the hook
 * `benchmark-clock --el utc <ms>` sets to the PC's UTC time at the call, carried forward by Android's elapsed real time
 * ([elapsed]), so that AndroidWorld's changes of the device's date do not move it. Unset, it is the device's clock
 * ([device]) and says so ([isDeviceClock]), so that the platform's trust decides. It lives in memory only: a restart of
 * Kestrel's process unsets it. Every form of the hook is refused unless [refusal] accepts the device.
 */
internal class BenchmarkClock(
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val device: () -> Long = System::currentTimeMillis,
    private val refusal: () -> String? = BenchmarkDevice::refusal,
) : NetworkTime {
    // The PC's UTC time minus the elapsed real time at the set, or null while unset.
    @Volatile
    private var offset: Long? = null

    override fun nowMillis(): Long = offset?.let { it + elapsed() } ?: device()

    override val isDeviceClock: Boolean get() = offset == null

    /** `benchmark-clock`: with [utc] sets the clock, with [clear] unsets it, and without either reads it. */
    fun hook(utc: Long?, clear: Boolean): String {
        refusal()?.let { throw HookError("the benchmark clock runs only on kestrel-aw: $it") }
        if (utc != null && clear) throw HookError("give --el utc <ms> or --ez clear true, not both")
        when {
            utc != null -> offset = utc - elapsed()
            clear -> offset = null
        }
        return state()
    }

    private fun state(): String = offset?.let { "clock=set skewMs=${device() - nowMillis()}" } ?: "clock=device"

    companion object {
        /** The process's one benchmark clock, which the hook installs into the graph's network clock at its first use. */
        val current: BenchmarkClock by lazy { BenchmarkClock() }
    }
}
