package dev.kestrel.commands

import org.junit.Assert.assertEquals
import org.junit.Test

class OpenAppsTest {
    private data class App(override val label: String, override val work: Boolean = false, val id: Int = 0) : InstalledApp

    private val clock = App("Clock")
    private val workClock = App("Clock", work = true)
    private val calendar = App("Calendar")
    private val otherClock = App("Clock", id = 1)

    private fun open(name: String, work: Boolean = false) = PhoneCommand.OpenApp(name, work)

    @Test
    fun theOwnersAppStandsForTheSameAppInTheWorkProfile() {
        val installed = InstalledApps(listOf(clock, workClock, calendar), WorkProfile.PRESENT)

        assertEquals(AppFind.One(clock), OpenApps.find(open("Clock"), installed))
        assertEquals(AppFind.One(workClock), OpenApps.find(open("Clock", work = true), installed))
    }

    @Test
    fun twoAppsWithTheNameAskWhichOneAndAnUnknownNameFindsNone() {
        val installed = InstalledApps(listOf(clock, otherClock, calendar), WorkProfile.ABSENT)

        assertEquals(AppFind.Several(listOf(clock, otherClock)), OpenApps.find(open("Clock"), installed))
        assertEquals(AppFind.None, OpenApps.find(open("Quorbex Zyntal"), installed))
        assertEquals(AppFind.None, OpenApps.find(open("Clock and set an alarm for seven"), installed))
    }

    @Test
    fun openWorkWithoutAUsableWorkProfileSaysWhyOnlyForAnAppOfTheOwners() {
        val absent = InstalledApps(listOf(clock), WorkProfile.ABSENT)
        val unsupported = InstalledApps(listOf(clock), WorkProfile.UNSUPPORTED)

        assertEquals(AppFind.NoWorkProfile(WorkProfile.ABSENT), OpenApps.find(open("Clock", work = true), absent))
        assertEquals(AppFind.NoWorkProfile(WorkProfile.UNSUPPORTED), OpenApps.find(open("Clock", work = true), unsupported))
        assertEquals(AppFind.None, OpenApps.find(open("Quorbex", work = true), absent))
    }

    @Test
    fun openWorkLooksOnlyAtTheWorkProfilesApps() {
        val installed = InstalledApps(listOf(clock, workClock, calendar), WorkProfile.PRESENT)

        assertEquals(AppFind.None, OpenApps.find(open("Calendar", work = true), installed))
    }
}
