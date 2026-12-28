package dev.kestrel.app.debug

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.NoGoal
import dev.kestrel.agent.goal.NoHistory
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.customization.RoundCustomizations
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.screen.ScreenServiceRule.Companion.KESTREL
import dev.kestrel.app.settings.AdvancedSettings
import dev.kestrel.conversation.goal.RoundGuidance
import dev.kestrel.conversation.goal.RoundSetup
import dev.kestrel.conversation.goal.RoundStart
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.safety.SelfChats
import dev.kestrel.screen.act.TouchBranch
import dev.kestrel.screen.act.TouchRule
import dev.kestrel.screen.act.TouchSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The agent's debug hooks of plan 5B (design D28 of sub-project 5), sent as scripts\hook.ps1 sends them. */
@RunWith(AndroidJUnit4::class)
class AgentHooksTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph

    @Test
    fun agentSettingsStoresTestModesNamesAndRefusesAnyOtherKeyWithoutItsValue() = runBlocking {
        val safety = graph.settings.get(SettingKeys.SAFETY)
        val aliases = graph.goalEnvironment.selfChatAliases
        try {
            val refused = hook("AGENT_SETTINGS", "pin" to "4711")
            assertEquals("error: agent-settings has no key pin", failure(refused))
            assertFalse(refused.text.contains("4711"))

            val reply = answer(hook("AGENT_SETTINGS", "ownerEmails" to "owner@example.com", "whatsappOwnName" to "Test", "selfChatAliases" to "$FIXTURES=${SelfChats.TELEGRAM}"))

            assertEquals("ownerEmails=1 viberSelfChatName=unset whatsappOwnName=set selfChatAliases=1", reply.substringBefore(" datamarking="))
            assertEquals(listOf("owner@example.com"), graph.settings.get(SettingKeys.SAFETY).ownerEmails)
            assertEquals(mapOf(FIXTURES to SelfChats.TELEGRAM), graph.goalEnvironment.selfChatAliases)
        } finally {
            graph.settings.set(SettingKeys.SAFETY, safety)
            graph.goalEnvironment.selfChatAliases = aliases
        }
    }

    // Plan 6C: agent-settings stores the switch "Mark untrusted text", puts it back to its default, and refuses another value.
    @Test
    fun agentSettingsSwitchesDatamarkingAndPutsItBackToItsDefault() = runBlocking {
        val advanced = graph.settings.get(SettingKeys.ADVANCED)
        try {
            val on = answer(hook("AGENT_SETTINGS", "datamarking" to "true"))

            assertTrue(on, on.endsWith(" datamarking=on datamarkingChoice=on"))
            assertEquals(AdvancedSettings(datamarking = true), graph.settings.get(SettingKeys.ADVANCED))

            val back = answer(hook("AGENT_SETTINGS", "datamarking" to "default"))

            val default = if (AdvancedSettings.DATAMARKING_DEFAULT) "on" else "off"
            assertTrue(back, back.endsWith(" datamarking=$default datamarkingChoice=default"))
            assertEquals(AdvancedSettings(), graph.settings.get(SettingKeys.ADVANCED))
            assertEquals("error: add --es datamarking true, false or default", failure(hook("AGENT_SETTINGS", "datamarking" to "maybe")))
            assertEquals(AdvancedSettings(), graph.settings.get(SettingKeys.ADVANCED))
        } finally {
            graph.settings.set(SettingKeys.ADVANCED, advanced)
        }
    }

    @Test
    fun agentSettingsChangesNothingWhenTheAliasesAreInvalid() = runBlocking {
        val safety = graph.settings.get(SettingKeys.SAFETY)
        val aliases = graph.goalEnvironment.selfChatAliases
        try {
            val refused = hook("AGENT_SETTINGS", "ownerEmails" to "changed@example.com", "selfChatAliases" to FIXTURES)

            assertEquals("error: add --es selfChatAliases as pkg=pkg,pkg=pkg", failure(refused))
            assertEquals(safety, graph.settings.get(SettingKeys.SAFETY))
            assertEquals(aliases, graph.goalEnvironment.selfChatAliases)
        } finally {
            graph.settings.set(SettingKeys.SAFETY, safety)
            graph.goalEnvironment.selfChatAliases = aliases
        }
    }

    @Test
    fun theScriptedModelComesOnlyFromKestrelsFilesAndNeverReachesTheOwnersSpace() {
        val folder = File(context.filesDir, AgentScripts.FOLDER).apply { mkdirs() }
        val file = File(folder, "hooks-test.json").apply { writeText("""[{"tool": "fail", "arguments": {"reason": "I stop here."}}]""") }
        try {
            // A check reads the script by the scripted model's rules and installs nothing (plan 7G).
            graph.roundCustomizations.owner.scriptedModel = null
            assertEquals("script=valid replies=1", answer(hook("AGENT_SCRIPT", "file" to "hooks-test.json", "check" to true)))
            assertNull(graph.roundCustomizations.owner.scriptedModel)
            // No hook installs or clears a script in the owner's space (plan 9C): only an evaluation session's.
            assertEquals("error: ${VoiceHooks.MODEL_NEEDS_SESSION}", failure(hook("AGENT_SCRIPT", "file" to "hooks-test.json")))
            assertEquals("error: ${VoiceHooks.MODEL_NEEDS_SESSION}", failure(hook("AGENT_SCRIPT", "clear" to true)))
            assertNull(graph.roundCustomizations.owner.scriptedModel)
            assertTrue(failure(hook("AGENT_SCRIPT", "file" to "../hooks-test.json")).startsWith("error: add --es file"))
        } finally {
            graph.roundCustomizations.owner.scriptedModel = null
            file.delete()
        }
    }

    @Test
    fun anEvaluationScriptCannotPrepareOrPinAnotherSessionsRound() = runBlocking {
        val sessions = EvaluationSessions.of(graph)
        val source = sessions.create(RoundOverrides.NONE)
        try {
            val other = sessions.create(RoundOverrides.NONE)
            try {
                val folder = File(context.filesDir, AgentScripts.FOLDER).apply { mkdirs() }
                val file = File(folder, "session-script-test.json").apply { writeText("""[{"tool":"finish","arguments":{"summary":"Done."}}]""") }
                try {
                    fun start(session: String, guidance: RoundGuidance) =
                        RoundStart(1, mapOf(RoundCustomizations.OPTION to session), FakeOwner(), NoGoal, NoHistory, ModelChoice.Auto, guidance)
                    suspend fun routine(session: String) = graph.goalEnvironment.prepare(
                        RoundStart(1, emptyMap(), FakeOwner(), NoGoal, NoHistory, ModelChoice.Auto, RoundGuidance.Routine(CustomizationContext.Evaluation(session))),
                    )

                    assertEquals("script=installed replies=1", answer(hook("AGENT_SCRIPT", "file" to file.name, "session" to source)))
                    val rows = RoomCustomizationRows(requireNotNull(sessions.kept(other)).customizations)
                    suspend fun hasPins() = rows.read { it.usage(UsageIds.PINS) != null }
                    assertFalse(hasPins())
                    val foreign = graph.goalEnvironment.prepare(start(other, RoundGuidance.PinFirst))
                    if (foreign is RoundSetup.Ready) {
                        try {
                            foreign.pin?.let { requireNotNull(sessions.open(other)).store.commandEnded(it) }
                        } finally {
                            foreign.release()
                        }
                    }
                    assertFalse("A foreign script wrote the disposable session's open-pins usage row without a model request.", hasPins())
                    assertEquals(EndReason.NO_PROFILE, (foreign as? RoundSetup.Refused)?.end)
                    assertEquals(EndReason.NO_PROFILE, (routine(other) as? RoundSetup.Refused)?.end)
                    assertEquals("script=none", answer(hook("AGENT_SCRIPT", "clear" to true, "session" to other)))
                    val first = graph.goalEnvironment.prepare(start(source, RoundGuidance.PinFirst)) as RoundSetup.Ready
                    val pin = requireNotNull(first.pin)
                    try {
                        first.release()
                        val resumed = graph.goalEnvironment.prepare(start(other, RoundGuidance.Pinned(pin))) as RoundSetup.Ready
                        try {
                            assertEquals(pin.context, resumed.context)
                        } finally {
                            resumed.release()
                        }
                        (routine(source) as RoundSetup.Ready).release()
                    } finally {
                        requireNotNull(sessions.open(source)).store.commandEnded(pin)
                    }
                    assertEquals("script=none", answer(hook("AGENT_SCRIPT", "clear" to true, "session" to source)))
                    assertEquals(EndReason.NO_PROFILE, (routine(source) as? RoundSetup.Refused)?.end)
                } finally {
                    try {
                        answer(hook("AGENT_SCRIPT", "clear" to true, "session" to source))
                    } finally {
                        file.delete()
                    }
                }
            } finally {
                sessions.close(other)
            }
        } finally {
            sessions.close(source)
        }
        Unit
    }

    @Test
    fun selfchatCheckAndTheTreeReadTheFixtureWithoutItsTexts() = runBlocking {
        val aliases = graph.goalEnvironment.selfChatAliases
        graph.goalEnvironment.selfChatAliases = mapOf(FIXTURES to SelfChats.TELEGRAM)
        val tree = File(context.cacheDir, AgentTaskHooks.TREE_FILE)
        try {
            screen.open("MessengerActivity", "Saved Messages", "--es chat saved")
            assertEquals("selfchat=yes signs=telegram-title,telegram-toolbar", answer(hook("SELFCHAT_CHECK")))
            screen.open("MessengerActivity", "Ana Petrović", "--es chat ana")
            assertEquals("selfchat=no signs=none", answer(hook("SELFCHAT_CHECK")))

            val written = answer(hook("AGENT_TREE"))

            assertTrue(Regex("tree=written path=cache/agent-tree\\.json windows=\\d+ elements=\\d+").matches(written))
            val json = tree.readText()
            assertTrue(json.contains("labelLength"))
            assertFalse(json.contains("Petrovi") || json.contains("See you"))
        } finally {
            graph.goalEnvironment.selfChatAliases = aliases
            tree.delete()
        }
    }

    @Test
    fun screenTapTapsByTheLabelAndRefusesKestrelsOwnApp() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")

        assertEquals("tapped=true count=1", answer(hook("SCREEN_TAP", "label" to "SEND")))
        screen.awaitElement { it.label == "Clicked Send" }
        assertEquals("tapped=false count=0", answer(hook("SCREEN_TAP", "label" to "no-such-label")))

        screen.shell("am start -W -n $KESTREL/.app.MainActivity")
        screen.awaitElement { it.packageName == KESTREL }
        assertEquals("tapped=false error=refused", answer(hook("SCREEN_TAP", "label" to "Back")))
    }

    @Test
    fun screenTapTakesAPartOfALabelALongPressAndAPackageThatMustBeInFront() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")

        assertEquals("tapped=false error=elsewhere", answer(hook("SCREEN_TAP", "label" to "SEND", "package" to "com.google.android.gm")))
        assertEquals("tapped=true count=1", answer(hook("SCREEN_TAP", "contains" to "SEN", "long" to true, "package" to FIXTURES)))
        screen.awaitElement { it.label == "Long-pressed Send" }
        assertEquals("error: add --es label <text> or --es contains <text>", failure(hook("SCREEN_TAP", "package" to FIXTURES)))
    }

    @Test
    fun networkAllowlistNamesTheModelHostsAndOnlyHostNames() = runBlocking {
        val reply = answer(hook("NETWORK_ALLOWLIST"))

        assertTrue(reply, Regex("^hosts=(none|[a-z0-9.,*-]+) modelHosts=[a-z0-9.,*-]+ webMark=[0-9]+$").matches(reply))
        assertTrue(answer(hook("NETWORK_ALLOWLIST", "after" to reply.substringAfter("webMark="))).endsWith(" webHosts=none"))
        assertEquals("error: add --es after with a webMark of this hook", failure(hook("NETWORK_ALLOWLIST", "after" to "now")))
        assertTrue(reply, reply.contains("huggingface.co"))
    }

    @Test
    fun screenTapRefusesACallControlInAnyAppWithoutNamingIt() = runBlocking {
        screen.shell("run-as $FIXTURES rm -f files/presses.log")
        try {
            screen.open("MessengerActivity", "Ana Petrović", "--es chat ana")

            val reply = answer(hook("SCREEN_TAP", "label" to "Call"))

            assertEquals("tapped=false error=refused", reply)
            assertEquals("", screen.shell("run-as $FIXTURES cat files/presses.log").trim())
        } finally {
            screen.shell("run-as $FIXTURES rm -f files/presses.log")
        }
    }

    @Test
    fun theTouchSourceAndTheCacheFieldsAreStored() = runBlocking {
        val source = graph.settings.get(SettingKeys.TOUCH_RULE)
        val fields = graph.settings.get(SettingKeys.AGENT_CACHE_FIELDS)
        try {
            val touch = answer(hook("AGENT_TOUCH_SOURCE", "rule" to "CREDITS", "branch" to "B"))

            assertTrue(touch, touch.startsWith("rule=CREDITS branch=B sdk="))
            assertEquals(TouchSource(TouchRule.CREDITS, TouchBranch.B), graph.screen.value?.touchSource)
            assertEquals(
                "anthropicMarks=on responsesExplicit=on chatCopilotMarks=off",
                answer(hook("AGENT_CACHE", "field" to "chatCopilotMarks", "on" to false)),
            )
        } finally {
            graph.settings.set(SettingKeys.TOUCH_RULE, source)
            graph.screen.value?.touchSource = source
            graph.settings.set(SettingKeys.AGENT_CACHE_FIELDS, fields)
        }
    }

    // Plan 8E: the test alias goes into an evaluation session's store only; a call without a session is refused, so that no
    // test alias ever reaches the owner's store.
    @Test
    fun agentMemoryAddsAndRemovesATestAliasByItsKey() = runBlocking {
        assertNotEquals(HookReply.OK, hook("AGENT_MEMORY", "add" to true, "key" to "hooks-test", "text" to "Saved").code)
        val sessions = EvaluationSessions.of(graph)
        val session = sessions.create(RoundOverrides.NONE)
        try {
            assertTrue(answer(hook("AGENT_MEMORY", "session" to session, "add" to true, "key" to "hooks-test", "text" to "Saved")).endsWith(" added=hooks-test"))
            assertEquals("has=yes", answer(hook("AGENT_MEMORY", "session" to session, "has" to true, "key" to "hooks-test")))

            answer(hook("AGENT_MEMORY", "session" to session, "remove" to true, "key" to "hooks-test"))

            assertEquals("has=no", answer(hook("AGENT_MEMORY", "session" to session, "has" to true, "key" to "hooks-test")))
        } finally {
            sessions.close(session)
        }
    }

    /** Sends a command the way scripts/hook.ps1 does, with content call from the shell. */
    private fun hook(command: String, vararg extras: Pair<String, Any>): HookReply = ShellHooks(screen::shell).call(command, *extras)

    /** The text of a successful answer. */
    private fun answer(reply: HookReply): String {
        assertEquals(reply.text, HookReply.OK, reply.code)
        return reply.text
    }

    /** The text of an error's answer. */
    private fun failure(reply: HookReply): String {
        assertEquals(reply.text, HookReply.FAILED, reply.code)
        return reply.text
    }
}
