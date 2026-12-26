package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Adb
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Refusal
import kotlin.time.Duration.Companion.seconds

/**
 * AndroidWorld's clock on kestrel-aw, for the probe's reproduction of the clock's conflict (plan 9B, decision 8): [freeze]
 * does what AndroidWorld's `datetime_utils.setup_datetime` and `set_datetime` do at the pin, in their order (root,
 * `auto_time` and `auto_time_zone` off, 24-hour time, the time zone UTC through the alarm service, the date of
 * `device_constants.DT`, 2023-10-15 15:34 UTC), after it pushed the restore of what it changes; [restore] puts the
 * automatic time and time zone back on, and the time zone and the hour format that [freeze] read.
 */
class FrozenDate(private val adb: Adb, private val device: Device) {
    /** Sets AndroidWorld's date, after [push] recorded how to put the clock back. */
    fun freeze(push: (DeviceRestore.Clock) -> Unit) {
        val zone = device.read("getprop persist.sys.timezone").joinToString("").trim().ifEmpty { throw Refusal("The device's time zone could not be read.") }
        val hours = device.read("settings get system time_12_24").joinToString("").trim().takeIf { it.isNotEmpty() && it != "null" }
        push(DeviceRestore.Clock(zone, hours))
        root()
        for (command in FREEZE) device.idempotent(command)
    }

    /**
     * [body] under AndroidWorld's clock, which is put back however [body] ends; until then its restore is on the trial's
     * [restores], so that a crash leaves it for `close`.
     */
    fun <T> around(restores: BenchmarkRestores, body: () -> T): T {
        var change: DeviceRestore.Clock? = null
        try {
            freeze { change = it; restores.push(it) }
            return body()
        } finally {
            change?.let {
                restore(device, it)
                restores.remove(it)
            }
        }
    }

    // `adb root` restarts adbd, so the device is waited for again before the next command.
    private fun root() {
        val rooted = adb.host(listOf("root"), ROOT)
        if (rooted.exitCode != 0) throw Refusal("adb root failed on ${adb.serial}: ${rooted.err.trim()}")
        val back = adb.host(listOf("wait-for-device"), ROOT)
        if (back.exitCode != 0) throw Refusal("${adb.serial} did not come back after adb root.")
    }

    companion object {
        /** Puts back what [freeze] changed: the automatic time and time zone on, and [clock]'s time zone and hour format. */
        fun restore(device: Device, clock: DeviceRestore.Clock) {
            device.idempotent("settings put global auto_time 1")
            device.idempotent("settings put global auto_time_zone 1")
            device.idempotent("service call alarm 3 s16 ${clock.timeZone}")
            device.idempotent(clock.hourFormat?.let { "settings put system time_12_24 $it" } ?: "settings delete system time_12_24")
        }

        /** AndroidWorld's `device_constants.DT`, as `date` takes it (`%m%d%H%M%y.%S`). */
        const val DATE = "1015153423.00"

        /** The settings and the date in AndroidWorld's order. */
        val FREEZE = listOf(
            "settings put global auto_time 0",
            "settings put global auto_time_zone 0",
            "settings put system time_12_24 24",
            "service call alarm 3 s16 UTC",
            "date $DATE",
        )
        private val ROOT = 60.seconds
    }
}
