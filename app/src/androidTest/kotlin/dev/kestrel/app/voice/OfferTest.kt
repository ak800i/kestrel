package dev.kestrel.app.voice

import android.os.SystemClock
import dev.kestrel.app.conversation.ConversationTests
import dev.kestrel.app.debug.ClipMicrophone
import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.app.orchestrator.OfferRules
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.voice.SAMPLE_RATE
import dev.kestrel.voice.models.Engine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement

/**
 * The "Ask Kestrel?" offer with the real engines, on Kestrel's own voice played through a stand-in microphone (design
 * spec, sections 22.7.2 and 22.7.4): an unnamed phrase and an unnamed "yes", as from a TV, start nothing, and the offer
 * ends at its one deadline, however long the recogniser takes for the "yes"; "Kestrel, yes" gives the phrase to the
 * conversation as a spoken command. A test build runs no task without a test script, so the command ends at once with a
 * spoken sentence that says so (design D28 of sub-project 5). The offer needs a focus that Kestrel can read, and its
 * bar is the screen's, so the tests turn Kestrel's accessibility service on, with the commands fixture in front, whose
 * labels the phrase does not name, and off again afterwards, as the voice tests after them expect.
 */
class OfferTest {
    // Before ScreenServiceRule, so that a run without the models changes nothing on the device.
    @get:Rule(order = 0)
    val models = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                VoiceTests.assumeModels(Engine.VAD, Engine.KWS, Engine.ASR, Engine.TTS)
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 1)
    val screen = ScreenServiceRule()

    private val graph = VoiceTests.graph
    private val listening = graph.listening
    private val clip = ClipMicrophone()
    private var started = 0L

    @Before
    fun setUp() {
        VoiceTests.grantListeningPermissions()
        ConversationTests.close()
        started = System.currentTimeMillis()
    }

    @After
    fun tearDown() {
        try {
            VoiceTests.stopListening()
        } finally {
            VoiceTests.turnOffAccessibilityService()
        }
    }

    // The unnamed "yes" counts only when the bar shows that it reached the standing offer and asked for the name; a
    // play that the detector or the recogniser missed, or read as other words, is played again, as in the named case.
    @Test
    fun anUnnamedPhraseAndAnUnnamedYesStartNothing() {
        val phrase = VoiceTests.speech("Open the email from Turkish Airlines.")
        val yes = VoiceTests.speech("Yes.")
        val before = graph.conversations.view.value.command
        start()

        repeat(PLAYS) {
            offer(phrase)
            val seen = SystemClock.uptimeMillis()
            clip.play(yes)
            val heard = VoiceTests.waitUntil(OfferRules.MILLIS + OfferTests.DEADLINE_SLACK_MILLIS) {
                listening.state.value.offer != null && screen.session.feedbackText?.startsWith(OfferTests.NEEDS_NAME_BAR) == true
            }
            if (heard) {
                check(VoiceTests.waitUntil(30_000) { listening.state.value.offer == null }) { "The offer did not end" }
                val stood = SystemClock.uptimeMillis() - seen
                assertTrue("The offer stood $stood ms after it was seen, past its deadline", stood <= OfferRules.MILLIS + OfferTests.DEADLINE_SLACK_MILLIS)
                assertEquals(before, graph.conversations.view.value.command)
                assertNull(graph.conversations.view.value.id)
                assertEquals(0, OfferTests.networkEntries(started))
                assertEquals(0, OfferTests.notes(OfferNote.ACCEPTED, started))
                return
            }
            check(VoiceTests.waitUntil(30_000) { listening.state.value.offer == null && listening.state.value.offerPause == null }) {
                "The offer and its pause did not end"
            }
        }
        throw AssertionError("The unnamed 'yes' did not reach the offer after $PLAYS plays; the state is ${listening.state.value}")
    }

    @Test
    fun kestrelYesGivesTheOfferedPhraseToTheConversationAsASpokenCommand() {
        val phrase = VoiceTests.speech("Open the email from Turkish Airlines.")
        val yes = VoiceTests.speech("Kestrel, yes.")
        val before = graph.conversations.view.value.command
        start()

        // The detector can miss the short first word of a clip and the spotter the name; an owner would say it again.
        repeat(PLAYS) {
            val offered = offer(phrase)
            clip.play(yes)
            if (VoiceTests.waitUntil(15_000) { graph.conversations.view.value.command > before }) {
                check(VoiceTests.waitUntil(30_000) { graph.conversations.outcome(before + 1) != null }) { "The command did not end" }
                val record = graph.conversations.view.value.records.last()
                assertEquals(offered, record.request)
                assertEquals(InputChannel.VOICE, record.channel)
                return
            }
            check(VoiceTests.waitUntil(30_000) { listening.state.value.offer == null && listening.state.value.offerPause == null }) {
                "The offer and its pause did not end"
            }
        }
        throw AssertionError("'Kestrel, yes' did not accept the offer after $PLAYS plays; the state is ${listening.state.value}")
    }

    // The accessibility service lets Kestrel start its microphone service from the background, as in RefusedReplyTest.
    private fun start() {
        screen.open("CommandsActivity", "Commands fixture")
        VoiceTests.startListening(clip)
        check(VoiceTests.waitUntil(15_000) { listening.state.value.apps != null }) { "Kestrel did not read the launcher's apps" }
    }

    // Plays [phrase] until an offer stands, and returns the offered words as the recogniser wrote them.
    private fun offer(phrase: FloatArray): String {
        repeat(PLAYS) {
            clip.play(phrase)
            if (VoiceTests.waitUntil(phrase.size * 1_000L / SAMPLE_RATE + 15_000) { listening.state.value.offer != null }) {
                return checkNotNull(listening.state.value.offer).phrase.text
            }
            check(VoiceTests.waitUntil(12_000) { listening.state.value.offerPause == null }) { "The pause did not end" }
        }
        throw AssertionError("No offer after $PLAYS plays; the state is ${listening.state.value}")
    }

    private companion object {
        const val PLAYS = 3
    }
}
