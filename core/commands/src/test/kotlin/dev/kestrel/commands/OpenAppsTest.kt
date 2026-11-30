package dev.kestrel.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    // Design spec, sections 9.5 and 22.7.2: the routing reads "an app and a task", and the words of X without its
    // ending, by the rule by which find() reads them.
    @Test
    fun anAppAndATaskAndTheWordsOfTheNameFollowFindsRule() {
        val installed = InstalledApps(listOf(App("Gmail"), App("Google"), App("Google Maps")), WorkProfile.ABSENT)

        assertTrue(OpenApps.namesAnAppAndATask(open("Gmail and find emails"), installed))
        assertTrue(OpenApps.namesAnAppAndATask(open("Google and search"), installed))
        assertFalse(OpenApps.namesAnAppAndATask(open("Gmail"), installed))
        assertFalse(OpenApps.namesAnAppAndATask(open("Google Map"), installed))
        // "Open work X" while the work profile's apps are unknown: find finds them unknown, so no app and task either.
        val unreadable = InstalledApps(listOf(App("Gmail")), WorkProfile.UNREADABLE)
        assertEquals(AppFind.Unknown, OpenApps.find(open("Gmail and reply", work = true), unreadable))
        assertFalse(OpenApps.namesAnAppAndATask(open("Gmail and reply", work = true), unreadable))
        assertTrue(OpenApps.namesAnAppAndATask(open("Gmail and reply"), unreadable))
        assertEquals(4, OpenApps.nameWords(open("the email from Ana please")))
        assertEquals(2, OpenApps.nameWords(open("the Clock app")))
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

    @Test
    fun anAppsExactNameWithMoreWordsAfterItIsATaskAndFindsNone() {
        val gmail = App("Gmail")
        val chrome = App("Chrome")
        val installed = InstalledApps(listOf(gmail, chrome, clock), WorkProfile.ABSENT)

        for (tail in listOf("Gmail and reply", "Chrome and search", "Gmail reply", "Clock and set an alarm for seven", "the Clock app and set an alarm")) {
            assertEquals(tail, AppFind.None, OpenApps.find(open(tail), installed))
        }
        // Polite words and "app" after the name are no task.
        assertEquals(AppFind.One(gmail), OpenApps.find(open("Gmail now"), installed))
        assertEquals(AppFind.One(clock), OpenApps.find(open("the Clock app now"), installed))
        assertEquals(AppFind.One(chrome), OpenApps.find(open("Chrome application"), installed))
    }

    @Test
    fun aLongerAppsNameThatStartsWithAnotherAppsNameStillFindsTheLongerOne() {
        val google = App("Google")
        val maps = App("Google Maps")
        val installed = InstalledApps(listOf(google, maps), WorkProfile.ABSENT)

        assertEquals(AppFind.One(maps), OpenApps.find(open("Google Maps"), installed))
        assertEquals(AppFind.One(google), OpenApps.find(open("Google"), installed))
        // The recogniser may drop a letter of the longer name: it is still that app, never "Google" with a task.
        assertEquals(AppFind.One(maps), OpenApps.find(open("Google Map"), installed))
        // Words that do not fit the longer name are a task after the shorter one.
        assertEquals(AppFind.None, OpenApps.find(open("Google and search"), installed))
        val youTube = InstalledApps(listOf(App("YouTube"), App("YouTube Music")), WorkProfile.ABSENT)
        assertEquals(AppFind.None, OpenApps.find(open("YouTube and reply"), youTube))
        assertEquals(AppFind.One(App("YouTube Music")), OpenApps.find(open("YouTube Music"), youTube))
    }

    @Test
    fun onlyAnExactNameFindsTheAppWhenExactnessIsAsked() {
        val gmail = App("Gmail")
        val installed = InstalledApps(listOf(gmail, clock), WorkProfile.ABSENT)

        assertEquals(AppFind.One(gmail), OpenApps.find(open("the Gmail app now"), installed, exact = true))
        assertEquals(AppFind.None, OpenApps.find(open("G mail"), installed, exact = true))
        assertEquals(AppFind.None, OpenApps.find(open("the mail"), installed, exact = true))
        assertEquals(AppFind.NoWorkProfile(WorkProfile.ABSENT), OpenApps.find(open("Clock", work = true), installed, exact = true))
    }

    @Test
    fun aWorkProfileWhoseAppsAreUnknownNeverStandsForNoApps() {
        val installed = InstalledApps(listOf(clock), WorkProfile.UNREADABLE)

        assertEquals(AppFind.Unknown, OpenApps.find(open("Clock", work = true), installed))
        assertEquals(AppFind.One(clock), OpenApps.find(open("Clock"), installed))
        // An app of the owner's is found, and an app with a task is none; any other name may be the work profile's.
        assertEquals(AppFind.Unknown, OpenApps.find(open("Quorbex"), installed))
        assertEquals(AppFind.None, OpenApps.find(open("Clock and set an alarm"), installed))
    }
}
