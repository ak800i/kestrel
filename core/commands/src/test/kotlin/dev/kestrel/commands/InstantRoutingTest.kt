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
    private val owners = InstalledApps(listOf(gmail, chrome, App("Clock"), App("Camera")), WorkProfile.ABSENT)
    private val withWork = InstalledApps(listOf(gmail, chrome, workGmail), WorkProfile.PRESENT)

    // The command that the executor runs for [text], as the tests before plan 8G checked it.
    private fun route(text: String, installed: InstalledApps<InstalledApp>? = owners, dictating: Boolean = false) =
        InstantRouting.route(text, installed, dictating)?.command

    private fun routed(text: String, installed: InstalledApps<InstalledApp>? = owners, dictating: Boolean = false) =
        InstantRouting.route(text, installed, dictating)

    private fun task(text: String, kind: TaskPhrase.Kind) = TaskPhrase(Command.Bare.of(text.trim()), kind)

    private fun bare(text: String) = Command.Bare.of(text.trim())

    @Test
    fun anOpenThatNamesAnInstalledAppIsAnInstantCommand() {
        assertEquals(PhoneCommand.OpenApp("Gmail", work = false), route("Open Gmail."))
        assertEquals(PhoneCommand.OpenApp("Chrome", work = false), route("Launch Chrome please"))
        assertEquals(PhoneCommand.OpenApp("Camera now", work = false), route("open Camera now"))
        // The open command's own matching: a near miss still names the app, and "Which one?" offers it.
        assertEquals(PhoneCommand.OpenApp("G mail", work = false), route("Open G mail"))
    }

    @Test
    fun anOpenWithMoreWordsAfterTheAppsNameIsNoCommandButBareSpeech() {
        for (said in listOf(
            "Open Gmail and find emails from Turkish Airlines", "Open Gmail and reply", "Launch Chrome and search.",
            "Open Clock and set an alarm for seven", "Please open Gmail and find emails from Turkish Airlines.",
        )) {
            assertEquals(said, bare(said), route(said))
        }
    }

    @Test
    fun anOpenThatNamesNoInstalledAppIsBareSpeech() {
        assertEquals(bare("Open Quorbex Zyntal."), route("Open Quorbex Zyntal."))
        assertEquals(bare("Open the attachment and check it"), route("Open the attachment and check it"))
        assertEquals(bare("Open Gmail."), route("Open Gmail.", InstalledApps(emptyList(), WorkProfile.ABSENT)))
    }

    @Test
    fun openWorkLooksInTheWorkProfile() {
        assertEquals(PhoneCommand.OpenApp("Gmail", work = true), route("Open work Gmail.", withWork))
        assertEquals(PhoneCommand.OpenApp("Gmail", work = true), route("Open Gmail in the work profile.", withWork))
        // Chrome is only the owner's: the work profile has no app of that name.
        assertEquals(bare("Open work Chrome."), route("Open work Chrome.", withWork))
        assertEquals(bare("Open work Gmail and reply to Ana."), route("Open work Gmail and reply to Ana.", withWork))
        // Without a work profile that Kestrel can use, an app of the owner's keeps the command, which says why it cannot
        // open the work app; a name of no app is bare speech.
        assertEquals(PhoneCommand.OpenApp("Gmail", work = true), route("Open work Gmail."))
        assertEquals(PhoneCommand.OpenApp("Gmail", work = true), route("Open work Gmail.", InstalledApps(listOf(gmail), WorkProfile.UNSUPPORTED)))
        assertEquals(bare("Open work Quorbex."), route("Open work Quorbex."))
    }

    @Test
    fun thePunctuationOfDictationAndTheOtherCommandsStayAsTheParserReadsThem() {
        val none = InstalledApps<InstalledApp>(emptyList(), WorkProfile.ABSENT)
        for (said in listOf(
            "open quote", "Open quote hello close quote", "open parenthesis", "Open notifications.", "Open apps.",
            "Open tutorial.", "Scroll down.", "Tap Send", "Send", "Call Ana", "I think we should go back later.",
        )) {
            assertEquals(said, CommandParser.parse(said), route(said, none))
        }
    }

    @Test
    fun anAppsNameWithATaskStaysATaskWhenALongerAppsNameStartsWithIt() {
        val longer = InstalledApps(listOf(App("YouTube"), App("YouTube Music"), App("Google"), App("Google Maps")), WorkProfile.ABSENT)

        assertEquals(bare("Open YouTube and reply"), route("Open YouTube and reply", longer))
        assertEquals(bare("Open Google and search"), route("Open Google and search", longer))
        assertEquals(PhoneCommand.OpenApp("YouTube Music", work = false), route("Open YouTube Music", longer))
        assertEquals(PhoneCommand.OpenApp("Google Map", work = false), route("Open Google Map", longer))
    }

    @Test
    fun whileDictatingOnlyAnAppsExactNameMakesAnOpenACommand() {
        assertEquals(PhoneCommand.OpenApp("Gmail", work = false), route("Open Gmail.", dictating = true))
        assertEquals(PhoneCommand.OpenApp("the Gmail app", work = false), route("Open the Gmail app please", dictating = true))
        assertEquals(PhoneCommand.OpenApp("Gmail", work = true), route("Open work Gmail.", withWork, dictating = true))
        // A near miss is typed while dictating, and names the app otherwise.
        assertEquals(bare("Open G mail"), route("Open G mail", dictating = true))
        assertEquals(bare("open the mail"), route("open the mail", dictating = true))
        assertEquals(PhoneCommand.OpenApp("G mail", work = false), route("Open G mail", dictating = false))
        assertEquals(bare("Open Gmail and reply"), route("Open Gmail and reply", dictating = true))
    }

    @Test
    fun beforeTheAppsAreReadAnOpenStaysAnInstantCommand() {
        assertEquals(PhoneCommand.OpenApp("Quorbex", work = false), route("Open Quorbex", installed = null))
        // While the work profile's apps are unknown, an "open" that may name one stays a command, which says so.
        val unreadable = InstalledApps(listOf(gmail), WorkProfile.UNREADABLE)
        assertEquals(PhoneCommand.OpenApp("Gmail", work = true), route("Open work Gmail.", unreadable))
        assertEquals(PhoneCommand.OpenApp("Quorbex", work = false), route("Open Quorbex", unreadable))
        // While dictating, the words are typed.
        assertEquals(bare("Open Quorbex"), route("Open Quorbex", unreadable, dictating = true))
    }

    @Test
    fun anUtteranceWithoutWordsHasNoRoute() {
        assertNull(route(" ?! "))
    }

    // Design spec, section 22.7.2: the first kind of a phrase that is clearly a task, an app and a task.
    @Test
    fun anOpenOfAnAppAndATaskIsATaskPhrase() {
        for (said in listOf(
            "Open Gmail and find emails from Turkish Airlines", "Launch Chrome and search.", "Please open Gmail and reply to Ana.",
            "Open Clock and set an alarm for seven",
        )) {
            assertEquals(said, task(said, TaskPhrase.Kind.APP_AND_TASK), routed(said))
        }
        assertEquals(
            task("Open work Gmail and reply to Ana.", TaskPhrase.Kind.APP_AND_TASK),
            routed("Open work Gmail and reply to Ana.", withWork),
        )
    }

    // The second kind: three words or more that name no app that the launcher shows.
    @Test
    fun anOpenOfThreeWordsOrMoreThatNamesNoAppIsATaskPhrase() {
        for (said in listOf("Open the email from Turkish Airlines", "Open the attachment and check it", "Launch the app that plays my podcasts.")) {
            assertEquals(said, task(said, TaskPhrase.Kind.NO_APP), routed(said))
        }
    }

    // A short miss stays the near miss that the matcher answers, or bare speech; an app's name, the punctuation of
    // dictation, a sentence without "open" at its start and an "open" before the apps are read are no task phrase.
    @Test
    fun shortMissesNamesAndEveryOtherPhraseAreNoTaskPhrase() {
        val longer = InstalledApps(listOf(App("Google"), App("Google Maps")), WorkProfile.ABSENT)

        assertEquals(Route.Instant(PhoneCommand.OpenApp("G mail", work = false)), routed("Open G mail"))
        assertEquals(Route.Instant(bare("Open Quorbex Zyntal.")), routed("Open Quorbex Zyntal."))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Camera now", work = false)), routed("open Camera now"))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Google Map", work = false)), routed("Open Google Map", longer))
        assertEquals(Route.Instant(checkNotNull(CommandParser.parse("open quote"))), routed("open quote"))
        val chatter = "I think we should open the email later."
        assertEquals(Route.Instant(checkNotNull(CommandParser.parse(chatter))), routed(chatter))
        assertTrue(routed(chatter)?.command is Command.Bare)
        assertTrue(routed("Open the email from Turkish Airlines", installed = null) is Route.Instant)
        assertFalse("Turkish" in task("Open the email from Turkish Airlines", TaskPhrase.Kind.NO_APP).toString())
    }

    // The classification never reads `exact`: while dictating, the kind is the open command's normal rule, so a near
    // miss of an app's name is typed and is no task phrase; and while X may name an unknown app, nothing is one.
    @Test
    fun whileDictatingTheKindReadsTheNormalRuleAndUnknownAppsAreNeverATaskPhrase() {
        val airline = InstalledApps(listOf(gmail, App("Turkish Airlines")), WorkProfile.ABSENT)
        val unreadable = InstalledApps(listOf(gmail), WorkProfile.UNREADABLE)
        val noApp = "Open the email from Turkish Airlines"
        val appAndTask = "Open Gmail and find emails from Turkish Airlines"

        assertEquals(task(noApp, TaskPhrase.Kind.NO_APP), routed(noApp, dictating = true))
        assertEquals(task(appAndTask, TaskPhrase.Kind.APP_AND_TASK), routed(appAndTask, dictating = true))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Turkish Air Lines", work = false)), routed("Open Turkish Air Lines", airline))
        assertEquals(Route.Instant(bare("Open Turkish Air Lines")), routed("Open Turkish Air Lines", airline, dictating = true))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("the email from Turkish Airlines", work = false)), routed(noApp, unreadable))
        assertEquals(Route.Instant(bare(noApp)), routed(noApp, unreadable, dictating = true))
    }

    @Test
    fun theInstalledAppsNeverShowANameInTheirTextForm() {
        val printed = InstalledApps(listOf(App("Secret Bank")), WorkProfile.PRESENT).toString()

        assertFalse(printed, "Secret" in printed)
        assertTrue(printed, "1" in printed)
    }
}
