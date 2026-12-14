package dev.kestrel.app.commands

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.commands.TextFieldTests.awaitFocus
import dev.kestrel.app.commands.TextFieldTests.awaitLine
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.ConversationTests
import dev.kestrel.app.conversation.InputIds
import dev.kestrel.app.debug.CardPress
import dev.kestrel.app.debug.CardPresser
import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.app.orchestrator.OfferRules
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.TestFinger
import dev.kestrel.app.voice.OfferTests
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.commands.Outcome
import dev.kestrel.safety.SensitiveKind
import dev.kestrel.screen.overlay.CARD_TITLE
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "Ask Kestrel?" offer on the device (design spec, section 22.7.4), through the same path as speech: each text goes
 * to Kestrel's Orchestrator as a transcript without the name, as a TV would say it, unless it starts with "Kestrel". The
 * agent's rounds run plan 5A's ScriptedModel (`graph.roundCustomizations.owner.scriptedModel`), so that no test calls a provider, and
 * the network log must get no entry while an offer stands. Like every command test, they run only through
 * scripts\command-test.ps1; a test that changes the agent-free list puts it back itself.
 */
@RunWith(AndroidJUnit4::class)
class OfferCommandsTest {
    @get:Rule(order = 0)
    val only = CommandTests.only

    @get:Rule(order = 1)
    val screen = ScreenServiceRule()

    private val graph get() = CommandTests.graph
    private var started = 0L

    @Before
    fun start() {
        CommandTests.start()
        started = System.currentTimeMillis()
        check(VoiceTests.waitUntil(15_000) { graph.listening.state.value.apps != null }) { "Kestrel did not read the launcher's apps" }
    }

    @After
    fun stop() {
        graph.roundCustomizations.owner.scriptedModel = null
        CommandTests.stop()
        screen.shell("input keyevent KEYCODE_HOME")
    }

    @Test
    fun theOwnersPhraseShowsTheBarAndTheCardWithoutARequestAndKestrelYesStartsAGoalWithIt() {
        val model = ScriptedModel(listOf(call("fail", null, null, null, "reason" to "I stop here.")))
        graph.roundCustomizations.owner.scriptedModel = model
        try {
            val before = graph.conversations.view.value.command
            offer()
            Thread.sleep(3_000)
            assertEquals("A request left the phone while the offer stood", 0, networkEntries())
            assertEquals("The offer started a command", before, graph.conversations.view.value.command)
            assertNoModelRequest(model)

            CommandTests.send("Kestrel, yes")

            assertGoalWithThePhrase(before, model)
            awaitNote(OfferNote.SHOWN)
            awaitNote(OfferNote.ACCEPTED)
        } finally {
            graph.roundCustomizations.owner.scriptedModel = null
            ConversationTests.close()
        }
    }

    @Test
    fun askOnTheCardStartsTheGoalToo() {
        val model = ScriptedModel(listOf(call("fail", null, null, null, "reason" to "I stop here.")))
        graph.roundCustomizations.owner.scriptedModel = model
        try {
            val before = graph.conversations.view.value.command
            offer()
            assertNoModelRequest(model)

            press(CardChoice.Ask)

            assertGoalWithThePhrase(before, model)
            awaitNote(OfferNote.ACCEPTED)
        } finally {
            graph.roundCustomizations.owner.scriptedModel = null
            ConversationTests.close()
        }
    }

    // The ambient case: the phrase, the TV's talk after it and then an unnamed "yes", as a TV says them, give no request,
    // no conversation, no record and so no allowance; the talk leaves the offer standing, and the offer times out at its
    // one deadline, 8 s after it showed: the "yes", late in its time, does not give it more.
    @Test
    fun anAmbientPhraseAndAnUnnamedYesStartNothingAndTheOfferTimesOut() {
        val before = graph.conversations.view.value.command
        offer()
        val seen = SystemClock.uptimeMillis()
        val shown = checkNotNull(graph.listening.state.value.offer).number
        Thread.sleep(2_000)

        CommandTests.send("And now the weather for the weekend.")
        Thread.sleep(3_000)
        assertEquals("The talk ended the offer", shown, graph.listening.state.value.offer?.number)
        assertTrue("The talk ran a command", CommandTests.noneEnded())

        CommandTests.send("yes")

        check(VoiceTests.waitUntil(2_000) { screen.session.feedbackText?.startsWith(OfferTests.NEEDS_NAME_BAR) == true }) {
            "The bar did not ask for the name"
        }
        assertNotNull("The unnamed yes ended the offer", graph.listening.state.value.offer)
        check(VoiceTests.waitUntil(12_000) { graph.listening.state.value.offer == null }) { "The offer did not time out" }
        val stood = SystemClock.uptimeMillis() - seen
        assertTrue("The offer stood $stood ms after it was seen, past its deadline", stood <= OfferRules.MILLIS + OfferTests.DEADLINE_SLACK_MILLIS)
        val view = graph.conversations.view.value
        assertNull("A conversation opened", view.id)
        assertEquals("A command started", before, view.command)
        assertTrue("A record was kept", view.records.isEmpty())
        assertEquals("A request left the phone", 0, networkEntries())
        assertFalse("The card stayed", screen.showsWindow(CARD_TITLE))
        awaitNote(OfferNote.TIMED_OUT)
        assertEquals(0, newNotes(OfferNote.ACCEPTED))
    }

    @Test
    fun noDismissATouchElsewhereAndTheTimeoutStartNothingAndLeaveNoRecord() {
        val before = graph.conversations.view.value.command
        val ends = listOf<Pair<String, () -> Unit>>(
            "no" to { CommandTests.send("no") },
            "Dismiss" to { press(CardChoice.Dismiss) },
            "a touch elsewhere" to ::touchElsewhere,
            "the timeout" to {},
        )
        for ((name, end) in ends) {
            offer()
            end()
            check(VoiceTests.waitUntil(12_000) { graph.listening.state.value.offer == null }) { "$name did not end the offer" }
            check(VoiceTests.waitUntil(3_000) { !screen.showsWindow(CARD_TITLE) }) { "The card stayed after $name" }
            assertEquals(name, before, graph.conversations.view.value.command)
            assertNull(name, graph.conversations.view.value.id)
        }
        awaitNote(OfferNote.DISMISSED, 2)
        awaitNote(OfferNote.ENDED, 1)
        awaitNote(OfferNote.TIMED_OUT, 1)
        assertEquals(0, networkEntries())
    }

    // With dictation on, the phrase is typed, in a password field spelled; with a goal open, unnamed speech is ignored,
    // because steering needs the name. No offer in any of them.
    @Test
    fun withDictationThePhraseIsTypedInAPasswordFieldSpelledAndWithAGoalOpenIgnored() {
        screen.open("EditActivity", "Edit fixture")
        assertEquals(Outcome.DONE, CommandTests.say("start editing Notes").outcome)
        screen.awaitFocus("text_notes")
        assertEquals(Outcome.DONE, CommandTests.say(PHRASE).outcome)
        screen.awaitLine("Notes: \"$PHRASE\" 48-48")
        assertEquals(Outcome.DONE, CommandTests.say("start editing Password").outcome)
        screen.awaitFocus("text_password")
        assertEquals(Outcome.DONE, CommandTests.say(PHRASE).outcome)
        screen.awaitLine("Password: 41 characters")
        assertNoOffer()

        val waits = List(5) { call("wait", null, null, null, "seconds" to 3, "reason" to "the page loads") }
        graph.roundCustomizations.owner.scriptedModel = ScriptedModel(waits + call("fail", null, null, null, "reason" to "I stop here."))
        try {
            screen.open("CommandsActivity", "Commands fixture")
            CommandTests.send("Kestrel, wait for the page")
            check(VoiceTests.waitUntil(10_000) { graph.listening.state.value.goal != null }) { "No goal opened" }
            CommandTests.send(PHRASE)
            Thread.sleep(2_000)
            assertTrue("An instant command ran while the goal was open", CommandTests.noneEnded())
            assertNoOffer()
        } finally {
            graph.roundCustomizations.owner.scriptedModel = null
            ConversationTests.close()
        }
    }

    // A sensitive field with the focus and the keyboard hidden, with dictation off for it, keeps the offer back by
    // privateInput alone, and the bar shows no heard words. The same fixture's plain Name field, in the same state, gives
    // the offer (aFieldThatBecomesAPasswordFieldOrGetsTheFocusEndsTheOfferAndItsWordsGo), so only the kind of the field
    // keeps it back here.
    @Test
    fun aSensitiveFieldWithTheFocusAndTheKeyboardHiddenGivesNoOffer() {
        for ((field, kind) in listOf("password" to SensitiveKind.PASSWORD, "card" to SensitiveKind.CREDENTIAL, "secret" to SensitiveKind.DATA_SENSITIVE)) {
            focusWithDictationOff(field, kind)

            assertEquals(field, Outcome.IGNORED, CommandTests.say(PHRASE).outcome)
            Thread.sleep(1_000)

            assertNoOffer()
            assertFalse(field, screen.session.feedbackText.orEmpty().contains("Turkish"))
        }
    }

    // A field that turns sensitive while an offer waits ends it. The Name field has the focus with dictation off and
    // the keyboard hidden, and the offer shows there; the change then makes it a password field and nothing else, so
    // that the sensitive field is the one exclusion that becomes true. A field that gets the focus with the keyboard
    // ends the offer too.
    @Test
    fun aFieldThatBecomesAPasswordFieldOrGetsTheFocusEndsTheOfferAndItsWordsGo() {
        focusWithDictationOff("name", null)
        offer(stage = false)
        change("password")
        check(VoiceTests.waitUntil(5_000) { graph.commands.focus().let { it != null && !it.dictating && !it.typing && it.privateInput == SensitiveKind.PASSWORD } }) {
            "The Name field is not a password field with dictation off and the keyboard hidden after the change"
        }

        screen.open("SensitiveActivity", "Sensitive fixture")
        offer(stage = false)
        change("focus")

        awaitNote(OfferNote.ENDED, 2)
    }

    // An agent-free app that comes to the front ends the offer, and only because it is agent-free: with the list as it
    // was, the same change of the app in front keeps the offer standing.
    @Test
    fun anAgentFreeAppThatComesToTheFrontEndsTheOffer() {
        val stored = runBlocking { graph.settings.get(SettingKeys.AGENT_FREE_APPS) }
        try {
            check(!graph.listening.state.value.agentFree.isAgentFree(ScreenServiceRule.FIXTURES)) { "The fixture app is agent-free already" }
            offerWithSettingsInFront()
            val shown = checkNotNull(graph.listening.state.value.offer).number
            fixtureToTheFront()
            assertEquals("A change to an app that is not agent-free ended the offer", shown, graph.listening.state.value.offer?.number)
            check(VoiceTests.waitUntil(12_000) { graph.listening.state.value.offer == null }) { "The offer did not time out" }
            awaitNote(OfferNote.TIMED_OUT)

            runBlocking { graph.settings.set(SettingKeys.AGENT_FREE_APPS, stored.copy(added = stored.added + ScreenServiceRule.FIXTURES)) }
            check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.agentFree.isAgentFree(ScreenServiceRule.FIXTURES) }) { "The list did not reach the rules" }
            offerWithSettingsInFront()

            screen.open("CommandsActivity", "Commands fixture")

            check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.offer == null }) { "The agent-free app did not end the offer" }
            awaitNote(OfferNote.ENDED)
        } finally {
            runBlocking { graph.settings.set(SettingKeys.AGENT_FREE_APPS, stored) }
        }
    }

    @Test
    fun whileTheMediaFixturePlaysKestrelYesDoesNotAcceptAndAskDoes() {
        val model = ScriptedModel(listOf(call("fail", null, null, null, "reason" to "I stop here.")))
        graph.roundCustomizations.owner.scriptedModel = model
        try {
            screen.open("MediaActivity", "Media fixture")
            check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.otherAudio }) { "Kestrel did not hear the fixture's audio" }
            val before = graph.conversations.view.value.command
            offer(stage = false)

            CommandTests.send("Kestrel, yes")
            check(VoiceTests.waitUntil(3_000) { screen.session.feedbackText?.startsWith("Another app plays audio, so tap Ask.") == true }) {
                "The bar did not ask for the button"
            }
            assertNotNull("The named yes ended the offer", graph.listening.state.value.offer)
            assertEquals("The named yes started a command", before, graph.conversations.view.value.command)
            assertNoModelRequest(model)
            press(CardChoice.Ask)

            assertGoalWithThePhrase(before, model)
        } finally {
            graph.roundCustomizations.owner.scriptedModel = null
            screen.shell("am force-stop ${ScreenServiceRule.FIXTURES}")
            ConversationTests.close()
        }
    }

    // Says the phrase without the name; its bare speech acts on nothing, and the offer then stands with its words on the
    // bar and its card on the screen. [stage] opens the commands fixture first, whose labels the phrase does not name.
    private fun offer(stage: Boolean = true) {
        if (stage) screen.open("CommandsActivity", "Commands fixture")
        check(VoiceTests.waitUntil(12_000) { graph.listening.state.value.offerPause == null }) { "The pause after the last offer did not end" }
        val report = CommandTests.say(PHRASE)
        assertEquals("Bare", report.kind)
        assertEquals(Outcome.IGNORED, report.outcome)
        check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.offer != null }) { "No offer; the state is ${graph.listening.state.value}" }
        check(VoiceTests.waitUntil(5_000) { screen.session.feedbackText?.startsWith("Ask Kestrel: \"$PHRASE\"?") == true }) { "The bar did not show the offer" }
        check(VoiceTests.waitUntil(5_000) { screen.showsWindow(CARD_TITLE) }) { "The card did not show" }
    }

    // Presses the offer's card's [choice] as the owner's tap, once the card is armed.
    private fun press(choice: CardChoice) {
        val presser = CardPresser(graph.cardDesk, InputIds::next)
        val pressed = VoiceTests.waitUntil(5_000) {
            val key = graph.cardDesk.open.value?.key ?: return@waitUntil false
            runBlocking { presser.press(key, null, choice) } == CardPress.PRESSED
        }
        check(pressed) { "The card's $choice was not pressed" }
    }

    // A finger's tap in the upper third of the screen, away from the card at the bottom.
    private fun touchElsewhere() {
        val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        TestFinger(screen.automation).use { finger -> runBlocking { finger.tap(metrics.widthPixels / 2, metrics.heightPixels / 3) } }
    }

    // Opens the sensitive fixture with [field] focused, stops dictation for it, and waits until Kestrel reads that field
    // as focused, of [kind] (null: a plain field), with dictation off and the keyboard hidden. `focus()` is null while
    // Kestrel cannot read the focus; the checks below require a focus that it read.
    private fun focusWithDictationOff(field: String, kind: SensitiveKind?) {
        screen.open("SensitiveActivity", "Sensitive fixture", "--es focus $field")
        if (kind == null) {
            screen.awaitFocus("sensitive_$field")
        } else {
            check(VoiceTests.waitUntil(5_000) { graph.commands.focus()?.privateInput == kind }) { "Kestrel did not see the $field field" }
        }
        CommandTests.say("stop editing")
        check(VoiceTests.waitUntil(5_000) { graph.commands.focus().let { it != null && !it.dictating && !it.typing && it.privateInput == kind } }) {
            "The $field field is not focused with dictation off and the keyboard hidden"
        }
    }

    // Sends the sensitive fixture's [change] while an offer stands, and waits until the offer, its card and its words on
    // the bar have gone.
    private fun change(change: String) {
        screen.shell("am broadcast -a dev.kestrel.testapp.SENSITIVE -p ${ScreenServiceRule.FIXTURES} --es change $change")
        check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.offer == null }) { "The $change did not end the offer" }
        check(VoiceTests.waitUntil(3_000) { !screen.showsWindow(CARD_TITLE) }) { "The card stayed after the $change" }
        assertFalse(change, screen.session.feedbackText.orEmpty().contains("Turkish"))
    }

    // Brings Android's Settings, which is not agent-free, to the front, and makes the offer show there.
    private fun offerWithSettingsInFront() {
        screen.shell("am start -W -a android.settings.SETTINGS")
        check(VoiceTests.waitUntil(5_000) { graph.commands.focus()?.front == SETTINGS }) { "Settings did not come to the front" }
        offer(stage = false)
    }

    // Brings the commands fixture to the front, and waits until Kestrel reads it in front and the settled screen that
    // follows has reached the rules.
    private fun fixtureToTheFront() {
        screen.open("CommandsActivity", "Commands fixture")
        check(VoiceTests.waitUntil(5_000) { graph.commands.focus()?.front == ScreenServiceRule.FIXTURES }) { "The fixture did not come to the front" }
        Thread.sleep(SETTLE_MILLIS)
    }

    private fun assertGoalWithThePhrase(before: Int, model: ScriptedModel) {
        check(VoiceTests.waitUntil(5_000) { graph.conversations.view.value.command > before }) { "No goal started" }
        val ended = AgentTests.ended(graph.conversations.view.value.command)
        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        assertTrue("The model did not get the phrase as the owner's task", PHRASE in AgentTests.texts(model))
        assertEquals(PHRASE, graph.conversations.view.value.records.last().request)
        assertNull(graph.listening.state.value.offer)
    }

    private fun assertNoOffer() {
        assertNull(graph.listening.state.value.offer)
        assertEquals(0, newNotes(OfferNote.SHOWN))
    }

    // The ScriptedModel's runs never go through the network log, so the model's own requests show that no round ran.
    private fun assertNoModelRequest(model: ScriptedModel) = assertTrue("The model got a request before the acceptance", model.requests.isEmpty())

    private fun networkEntries(): Int = OfferTests.networkEntries(started)

    private fun newNotes(note: OfferNote): Int = OfferTests.notes(note, started)

    private fun awaitNote(note: OfferNote, count: Int = 1) =
        check(VoiceTests.waitUntil(5_000) { newNotes(note) == count }) { "The activity log has ${newNotes(note)} new '${note.text}', not $count" }

    private companion object {
        const val PHRASE = "Open Gmail and find emails from Turkish Airlines"
        const val SETTINGS = "com.android.settings"

        // How long after Kestrel read a new screen the test waits for the settled screen's event to reach the rules: the
        // session reports it right after the snapshot that the read came from, and the Orchestrator handles it at once.
        const val SETTLE_MILLIS = 1_000L
    }
}
