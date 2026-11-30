package dev.kestrel.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantRoutingTest {
    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    private val gmail = App("Gmail")
    private val chrome = App("Chrome")
    private val workGmail = App("Gmail", work = true)
    private val owners = InstalledApps(listOf(gmail, chrome, App("Clock")), WorkProfile.ABSENT)
    private val withWork = InstalledApps(listOf(gmail, chrome, workGmail), WorkProfile.PRESENT)

    private fun route(text: String, installed: InstalledApps<InstalledApp>? = owners) = InstantRouting.route(text, installed)

    @Test
    fun anOpenThatNamesAnInstalledAppIsAnInstantCommand() {
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Gmail", work = false)), route("Open Gmail."))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Chrome", work = false)), route("Launch Chrome please"))
        // The open command's own matching: a near miss still names the app, and "Which one?" offers it.
        assertEquals(Route.Instant(PhoneCommand.OpenApp("G mail", work = false)), route("Open G mail"))
    }

    @Test
    fun anOpenWithMoreWordsAfterTheAppsNameGoesToTheAgent() {
        assertEquals(Route.Agent, route("Open Gmail and find emails from Turkish Airlines"))
        assertEquals(Route.Agent, route("Launch Chrome and search for kestrels."))
        assertEquals(Route.Agent, route("Please open Gmail and find emails from Turkish Airlines."))
    }

    @Test
    fun anOpenThatNamesNoInstalledAppGoesToTheAgent() {
        assertEquals(Route.Agent, route("Open Quorbex Zyntal."))
        assertEquals(Route.Agent, route("Open Gmail.", InstalledApps(emptyList(), WorkProfile.ABSENT)))
    }

    @Test
    fun openWorkLooksInTheWorkProfile() {
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Gmail", work = true)), route("Open work Gmail.", withWork))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Gmail", work = true)), route("Open Gmail in the work profile.", withWork))
        // Chrome is only the owner's: the work profile has no app of that name.
        assertEquals(Route.Agent, route("Open work Chrome.", withWork))
        assertEquals(Route.Agent, route("Open work Gmail and reply to Ana.", withWork))
        // Without a work profile that Kestrel can use, an app of the owner's keeps the command, which says why it cannot
        // open the work app; a name of no app goes to the agent.
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Gmail", work = true)), route("Open work Gmail."))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Gmail", work = true)), route("Open work Gmail.", InstalledApps(listOf(gmail), WorkProfile.UNSUPPORTED)))
        assertEquals(Route.Agent, route("Open work Quorbex."))
    }

    @Test
    fun thePunctuationOfDictationAndTheOtherCommandsStayAsTheParserReadsThem() {
        val none = InstalledApps<InstalledApp>(emptyList(), WorkProfile.ABSENT)
        for (said in listOf(
            "open quote", "Open quote hello close quote", "open parenthesis", "Open notifications.", "Open apps.",
            "Open tutorial.", "Scroll down.", "Tap Send", "Send", "Call Ana", "I think we should go back later.",
        )) {
            assertEquals(said, Route.Instant(checkNotNull(CommandParser.parse(said))), route(said, none))
        }
    }

    @Test
    fun beforeTheAppsAreReadAnOpenStaysAnInstantCommand() {
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Quorbex", work = false)), route("Open Quorbex", installed = null))
    }

    @Test
    fun anUtteranceWithoutWordsHasNoRoute() {
        assertNull(route(" ?! "))
    }

    @Test
    fun theInstalledAppsNeverShowANameInTheirTextForm() {
        val printed = InstalledApps(listOf(App("Secret Bank")), WorkProfile.PRESENT).toString()

        assertFalse(printed, "Secret" in printed)
        assertTrue(printed, "1" in printed)
    }
}
