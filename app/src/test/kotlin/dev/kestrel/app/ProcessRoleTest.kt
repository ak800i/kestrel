package dev.kestrel.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ProcessRoleTest {
    // Plan 8F, Task 10 (review round 2, N1): only the process named exactly as the package is Kestrel's main process; the
    // conversion-death harness's process and any other process of the package are auxiliary.
    @Test
    fun onlyThePackagesOwnProcessIsMain() {
        assertEquals(ProcessRole.MAIN, ProcessRole.of("dev.kestrel", "dev.kestrel"))
        assertEquals(ProcessRole.AUXILIARY, ProcessRole.of("dev.kestrel:conversion_death", "dev.kestrel"))
        assertEquals(ProcessRole.AUXILIARY, ProcessRole.of("dev.kestrel:other", "dev.kestrel"))
        assertEquals(ProcessRole.AUXILIARY, ProcessRole.of("dev.kestrel.other", "dev.kestrel"))
        assertEquals(ProcessRole.AUXILIARY, ProcessRole.of("", "dev.kestrel"))
    }
}
