package dev.kestrel.build

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DeviceTestsTest {
    // Plan 8H, Task 10: :app's own runnerBuilder joins the convention's listener, a listener of a module's own goes after
    // SyncAtRunStart, and an argument that holds one value is never set twice.
    @Test
    fun aModulesOwnRunnerArgumentsJoinTheListenerAndSyncAtRunStartStays() {
        val convention = mapOf("listener" to DeviceTestRunner.SYNC_LISTENER)

        val joined = DeviceTestRunner.join(convention, mapOf("runnerBuilder" to "dev.kestrel.app.OwnerStoreRunnerBuilder", "listener" to "a.Listener"))

        assertEquals(
            mapOf("listener" to "${DeviceTestRunner.SYNC_LISTENER},a.Listener", "runnerBuilder" to "dev.kestrel.app.OwnerStoreRunnerBuilder"),
            joined,
        )
        assertEquals(joined, DeviceTestRunner.join(joined, mapOf("listener" to "a.Listener")))
        assertThrows(IllegalStateException::class.java) { DeviceTestRunner.join(mapOf("timeout_msec" to "1000"), mapOf("timeout_msec" to "2000")) }
    }
}
