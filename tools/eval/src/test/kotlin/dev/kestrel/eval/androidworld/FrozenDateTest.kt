package dev.kestrel.eval.androidworld

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, Task 3, behaviour 7: the probe's AndroidWorld clock, set in AndroidWorld's order and put back however the probe ends. */
class FrozenDateTest {
    private val world = BenchmarkWorld()
    private val restores = BenchmarkRestores(world.trial)

    init {
        world.adb.settings["system/time_12_24"] = "12"
    }

    private fun clockCommands() = world.adb.commands.filter { it.startsWith("settings put") || it.startsWith("settings delete") || it.startsWith("service call alarm") || it.startsWith("date ") }

    @Test
    fun theClockIsSetInAndroidWorldsOrderAfterRootAndPutBackAfterTheProbe() {
        val during = FrozenDate(world.adb, world.device).around(restores) {
            assertEquals(1, restores.list().size)
            clockCommands().toList()
        }

        assertEquals(listOf(listOf("root"), listOf("wait-for-device")), world.adb.hostCommands.filter { it.first() in setOf("root", "wait-for-device") })
        assertEquals(FrozenDate.FREEZE, during)
        assertEquals(
            listOf("settings put global auto_time 1", "settings put global auto_time_zone 1", "service call alarm 3 s16 Europe/Belgrade", "settings put system time_12_24 12"),
            clockCommands().drop(FrozenDate.FREEZE.size),
        )
        assertEquals(emptyList<DeviceRestore>(), restores.list())
    }

    @Test
    fun theClockIsPutBackAlsoWhenTheProbeFails() {
        world.adb.settings.remove("system/time_12_24")

        assertThrows(IllegalStateException::class.java) { FrozenDate(world.adb, world.device).around(restores) { error("the task failed") } }

        assertTrue(clockCommands().takeLast(4).containsAll(listOf("settings put global auto_time 1", "settings delete system time_12_24")))
        assertEquals(emptyList<DeviceRestore>(), restores.list())
    }

    @Test
    fun aRestoreThatFailsStaysInTheTrialsFileForTheNextClose() {
        restores.push(DeviceRestore.Live(false))
        restores.push(DeviceRestore.Clock("UTC", null))
        val done = mutableListOf<String>()

        val failures = restores.runAll { change -> if (change is DeviceRestore.Live) error("no answer") else done.add(change.what) }

        assertEquals(listOf("the device's automatic time and its time zone back"), done)
        assertEquals(listOf("the live session closed again: no answer"), failures)
        assertEquals(listOf<DeviceRestore>(DeviceRestore.Live(false)), BenchmarkRestores(world.trial).list())
    }
}
