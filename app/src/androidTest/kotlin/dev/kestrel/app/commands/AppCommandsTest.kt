package dev.kestrel.app.commands

import android.content.pm.LauncherApps
import android.os.UserHandle
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.conversation.ConversationTests
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.commands.Outcome
import dev.kestrel.commands.WorkProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Open X" and "open work X" (design D9; research r21), with the emulator's Clock app in the owner's profile and in a work
 * profile that the tests make with `pm create-user --profileOf 0 --managed` and remove; one test pauses it.
 * command-test.ps1 also removes a profile that an interrupted run left. Without Kestrel's name, an "open" phrase that names
 * no installed app is bare speech, which starts no goal and says nothing; with the name, the words go to the agent whole
 * (design spec, section 9.5), whose round runs plan 5A's ScriptedModel, so that no test calls a provider.
 */
@RunWith(AndroidJUnit4::class)
class AppCommandsTest {
    // Before ScreenServiceRule, as in plan 3A's classes: a run without kestrelCommands=true skips each test before the rule
    // switches the accessibility services, and before @Before and @After run.
    @get:Rule(order = 0)
    val only = CommandTests.only

    @get:Rule(order = 1)
    val screen = ScreenServiceRule()

    private val launcher = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(LauncherApps::class.java)

    @Before
    fun start() {
        removeWorkProfiles()
        CommandTests.start()
        awaitWorkApps(false)
    }

    @After
    fun stop() {
        CommandTests.stop()
        removeWorkProfiles()
        screen.shell("input keyevent KEYCODE_HOME")
    }

    @Test
    fun openStartsTheAppThatTheOwnerNames() {
        assertEquals(Outcome.DONE, CommandTests.say("open Clock").outcome)

        assertTrue("Clock is not in front", PhoneTests.awaitActiveApp(screen.session, PhoneTests.CLOCK))
    }

    // Without the name, an "open" of an installed app with a task after it is bare speech, which acts on nothing here, so
    // it gets the "Ask Kestrel?" offer (design spec, section 22.7.2). The next unnamed phrase, another task phrase and so
    // neither an answer to the offer nor an instant command, leaves it standing and runs no command.
    @Test
    fun anUnnamedOpenWithATaskAfterTheAppsNameIsBareSpeech() {
        val state = CommandTests.graph.listening.state
        assertBareSpeech("open Clock and set an alarm for seven")
        check(VoiceTests.waitUntil(5_000) { state.value.offer != null }) { "The phrase got no offer" }
        val first = checkNotNull(state.value.offer).number

        CommandTests.send("open Clock and reply")
        Thread.sleep(2_000)

        assertTrue("The second phrase ran a command", CommandTests.noneEnded())
        assertEquals("The second phrase ended the first offer", first, state.value.offer?.number)
    }

    @Test
    fun anUnnamedOpenThatNamesNoAppIsBareSpeech() {
        assertBareSpeech("open Quorbex Zyntal")
    }

    @Test
    fun withTheNameAnOpenAndATaskGoesToTheAgentWhole() {
        assertGoesToTheAgent("open Clock and set an alarm for seven")
    }

    @Test
    fun openWorkWithoutAWorkProfileSaysSo() {
        assertEquals(Outcome.FAILED, CommandTests.say("open work Clock").outcome)

        CommandTests.awaitSaid(PhoneCommandTexts.NO_WORK_PROFILE)
    }

    @Test
    fun openWorkStartsTheWorkProfilesAppAndOpenTheOwnersOne() {
        val (user, _) = createWorkProfile()
        awaitWorkApps(true)

        assertEquals(Outcome.DONE, CommandTests.say("open work Clock").outcome)
        assertTrue("The work profile's Clock is not in front", VoiceTests.waitUntil(10_000) { resumed().contains("u$user ${PhoneTests.CLOCK}/") })

        assertEquals(Outcome.DONE, CommandTests.say("open Clock").outcome)
        assertTrue("The owner's Clock is not in front", VoiceTests.waitUntil(10_000) { resumed().contains("u0 ${PhoneTests.CLOCK}/") })
    }

    @Test
    fun aPausedWorkProfilesAppOpensAndKestrelSaysThatWorkAppsArePaused() {
        val (_, work) = createWorkProfile()
        val users = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(UserManager::class.java)
        // Pausing a profile needs MANAGE_USERS or MODIFY_QUIET_MODE, which only the shell holds here. The rule's UiAutomation
        // keeps the accessibility services on; Instrumentation.getUiAutomation() would connect it again without that flag
        // and turn Kestrel's service off.
        screen.automation.adoptShellPermissionIdentity()
        try {
            users.requestQuietModeEnabled(true, work)
        } finally {
            screen.automation.dropShellPermissionIdentity()
        }
        assertTrue("Android did not pause the work profile", VoiceTests.waitUntil(10_000) { users.isQuietModeEnabled(work) })
        awaitWorkApps(true)

        // Android shows its own dialog to turn work apps on.
        assertEquals(Outcome.DONE, CommandTests.say("open work Clock").outcome)
        CommandTests.awaitSaid(PhoneCommandTexts.WORK_APPS_PAUSED)
    }

    // Without the name the phrase is no command: it runs as bare speech, which finds no label here and is ignored without a
    // word, and no goal starts.
    private fun assertBareSpeech(phrase: String) {
        val before = CommandTests.graph.conversations.view.value.command
        val report = CommandTests.say(phrase)

        assertEquals("Bare", report.kind)
        assertEquals(Outcome.IGNORED, report.outcome)
        assertEquals("A goal started", before, CommandTests.graph.conversations.view.value.command)
        assertFalse("Kestrel said that it cannot find an app", CommandTests.spoken.any { it.startsWith(CANT_FIND) })
    }

    // With the name, the phrase starts no instant command: the conversation runs it as a goal, whose model gets the
    // owner's whole words after the name. The scripted model fails at once.
    private fun assertGoesToTheAgent(phrase: String) {
        val graph = CommandTests.graph
        val conversations = graph.conversations
        val model = ScriptedModel(listOf(call("fail", null, null, null, "reason" to "I stop here.")))
        graph.roundCustomizations.owner.scriptedModel = model
        try {
            val before = conversations.view.value.command
            CommandTests.send("Kestrel, $phrase")
            check(VoiceTests.waitUntil(5_000) { conversations.view.value.command > before }) { "The phrase started no goal" }
            val ended = AgentTests.ended(conversations.view.value.command)

            assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
            assertTrue("The model did not get the owner's whole words", phrase in AgentTests.texts(model))
            assertTrue("An instant command ran", CommandTests.noneEnded())
            assertFalse("Kestrel said that it cannot find an app", CommandTests.spoken.any { it.startsWith(CANT_FIND) })
        } finally {
            graph.roundCustomizations.owner.scriptedModel = null
            ConversationTests.close()
        }
    }

    // Waits until the Orchestrator's routing reads the apps of a work profile ([present]) or none, after a profile came or
    // went: Kestrel reads the apps again after Android's broadcast.
    private fun awaitWorkApps(present: Boolean) {
        val read = VoiceTests.waitUntil(15_000) {
            val apps = CommandTests.graph.listening.state.value.apps
            apps != null && (apps.workProfile == WorkProfile.PRESENT && apps.apps.any { it.work }) == present
        }
        assertTrue("Kestrel did not read the work profile's apps", read)
    }

    // Makes a work profile, starts it, waits until the launcher API lists it next to the profiles that were there before,
    // however many there are, and returns its user ID and its handle.
    private fun createWorkProfile(): Pair<String, UserHandle> {
        val before = launcher.profiles.toSet()
        val created = screen.shell("pm create-user --profileOf 0 --managed $PROFILE")
        val user = Regex("created user id (\\d+)").find(created)?.groupValues?.get(1) ?: throw AssertionError("No profile: $created")
        screen.shell("am start-user -w $user")
        var work: UserHandle? = null
        val listed = VoiceTests.waitUntil(15_000) {
            work = launcher.profiles.firstOrNull { it !in before }
            work != null
        }
        assertTrue("Android does not list the profile", listed)
        return user to checkNotNull(work)
    }

    // The resumed activity, with its user, as "u10 com.google.android.deskclock/...". It names no window content.
    private fun resumed(): String = screen.shell("dumpsys activity activities").lineSequence().firstOrNull { "topResumedActivity" in it }.orEmpty()

    private fun removeWorkProfiles() {
        for (match in Regex("UserInfo\\{(\\d+):$PROFILE:").findAll(screen.shell("pm list users"))) {
            screen.shell("pm remove-user ${match.groupValues[1]}")
        }
    }

    private companion object {
        const val PROFILE = "KestrelTest"
        const val CANT_FIND = "I can't find an app"
    }
}
