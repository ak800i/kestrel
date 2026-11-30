package dev.kestrel.app.commands

import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.WorkProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reads of the apps that "open X" chooses from (design spec, section 9.5): what a failed read leaves. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppCatalogTest {
    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    private class FakeSource : AppSource<App> {
        var owner: () -> List<App> = { listOf(App("Clock")) }
        var work: () -> WorkSource<App> = { WorkSource.Absent }

        override fun ownerApps() = owner()

        override fun workProfile() = work()
    }

    private val source = FakeSource()
    private val failures = mutableListOf<String>()

    private fun TestScope.catalog() = AppCatalog(backgroundScope, StandardTestDispatcher(testScheduler), source) { what, _ -> failures += what }

    private fun refused(): Nothing = throw SecurityException("refused")

    @Test
    fun aFirstReadThatFailsEndsTheCommandsWaitAtOnceWithoutAList() = runTest {
        source.owner = { refused() }
        val catalog = catalog()

        assertNull(catalog.current())
        assertTrue("The wait lasted ${testScheduler.currentTime} ms", testScheduler.currentTime < AppCatalog.READ_MILLIS)
        assertNull(catalog.installed.value)
        assertEquals(listOf("Reading the owner's apps"), failures)
    }

    @Test
    fun aLaterReadThatFailsKeepsTheLastList() = runTest {
        val catalog = catalog()
        catalog.reread()
        runCurrent()
        val first = catalog.installed.value

        source.owner = { refused() }
        catalog.reread()
        runCurrent()

        assertEquals(InstalledApps(listOf(App("Clock")), WorkProfile.ABSENT), first)
        assertEquals(first, catalog.installed.value)
    }

    @Test
    fun whenOnlyTheWorkProfileFailsTheOwnersFreshListIsKeptWithTheWorkProfilesLastApps() = runTest {
        val workClock = App("Clock", work = true)
        source.work = { WorkSource.Present { listOf(workClock) } }
        val catalog = catalog()
        catalog.reread()
        runCurrent()

        source.owner = { listOf(App("Clock"), App("Gmail")) }
        source.work = { WorkSource.Present { refused() } }
        catalog.reread()
        runCurrent()

        assertEquals(InstalledApps(listOf(App("Clock"), App("Gmail"), workClock), WorkProfile.PRESENT), catalog.installed.value)
    }

    @Test
    fun aWorkProfileThatFailsOnTheFirstReadHasUnknownApps() = runTest {
        source.work = { WorkSource.Present { refused() } }
        val catalog = catalog()

        assertEquals(InstalledApps(listOf(App("Clock")), WorkProfile.UNREADABLE), catalog.current())
        assertEquals(listOf("Reading the work profile's apps"), failures)
    }

    @Test
    fun theWorkProfilesKindsBecomeTheListsWorkProfile() = runTest {
        val catalog = catalog()
        source.work = { WorkSource.Unsupported }

        assertEquals(WorkProfile.UNSUPPORTED, catalog.current()?.workProfile)
    }
}
