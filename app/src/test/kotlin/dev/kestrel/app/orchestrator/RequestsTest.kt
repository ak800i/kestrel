package dev.kestrel.app.orchestrator

import dev.kestrel.conversation.model.InputIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestsTest {
    @Test
    fun theNameStartsATask() {
        assertEquals(Request.Task("open the settings."), Requests.read("Kestrel, open the settings.", spotted = false))
    }

    @Test
    fun aMisspeltNameStillStartsATask() {
        assertEquals(Request.Task("open Viber"), Requests.read("Kestral open Viber", spotted = false))
        assertEquals(Request.Task("call Ana."), Requests.read("Castrel, call Ana.", spotted = false))
        assertEquals(Request.Task("call Ana"), Requests.read("Kes trel, call Ana", spotted = false))
        assertEquals(Request.Task("send it"), Requests.read("Kestrel's send it", spotted = false))
        // Without removing the apostrophe, "s" would be a word of its own after the name.
        assertEquals(Request.Task("open Viber"), Requests.read("Kestral's open Viber", spotted = false))
    }

    @Test
    fun aNameFurtherAwayCountsOnlyWhenTheSpotterHeardIt() {
        assertEquals(Request.Task("open the settings"), Requests.read("Castro, open the settings", spotted = true))
        assertEquals(Request.Other("Castro, open the settings"), Requests.read("Castro, open the settings", spotted = false))
    }

    @Test
    fun theNameMayComeSecondAfterAGreetingOrWhenTheSpotterHeardIt() {
        assertEquals(Request.Task("open the settings."), Requests.read("Hey Kestrel, open the settings.", spotted = true))
        assertEquals(Request.Name, Requests.read("Hey Kes trel?", spotted = true))
        // The spotter often misses the name after another word, although the recogniser writes it as it is.
        assertEquals(Request.Task("open the settings."), Requests.read("Hey Kestrel, open the settings.", spotted = false))
        assertEquals(Request.Name, Requests.read("Hay Kestrel.", spotted = false))
        assertEquals(Request.Name, Requests.read("Um, Kestrel.", spotted = true))
        assertEquals(Request.Other("Um, Kestrel."), Requests.read("Um, Kestrel.", spotted = false))
        assertEquals(Request.Other("Hey Castro."), Requests.read("Hey Castro.", spotted = false))
    }

    @Test
    fun theOwnersLearnedWordBecomesTheNameOnlyWhereTheNameCanStand() {
        val learned = setOf("castro", "guesstrue")

        assertEquals("Kestrel, open the settings.", Requests.withName("Castro, open the settings.", learned, spotted = true))
        assertEquals("Kestrel, wake up", Requests.withName("Guess true, wake up", learned, spotted = true))
        assertEquals("Hey Kestrel!", Requests.withName("Hey Castro!", learned, spotted = true))
        assertEquals("Stop, Kestrel.", Requests.withName("Stop, Castro.", learned, spotted = true))
        assertEquals("Wake up, Kestrel.", Requests.withName("Wake up, Castro.", learned, spotted = true))
        assertEquals("Turn off, please, Kestrel.", Requests.withName("Turn off, please, Guess true.", learned, spotted = true))
        assertEquals("Never mind, Kestrel", Requests.withName("Never mind, Castro", learned, spotted = true))
        assertEquals("Stop it, Kestrel", Requests.withName("Stop it, Castro", learned, spotted = true))
        for (text in listOf("Call Castro.", "Read about Castro and Cuba.", "Open the page of Castro", "I guess true love wins.", "", "...")) {
            assertEquals(text, Requests.withName(text, learned, spotted = true))
        }
        assertEquals("Castro, open the settings.", Requests.withName("Castro, open the settings.", emptySet(), spotted = true))
    }

    // One misrecognition such as "guest room" must never start a task by itself: the spotter has to have heard the name too.
    @Test
    fun aLearnedWordCountsOnlyTogetherWithTheSpotter() {
        val learned = setOf("guestroom", "controls", "castro")

        for (text in listOf("Guest room, turn off the lights.", "Controls are on the left.", "Castro, open the settings.", "Wake up, Castro.")) {
            assertEquals(text, Requests.withName(text, learned, spotted = false))
        }
        assertEquals("Kestrel, open the settings.", Requests.withName("Castro, open the settings.", learned, spotted = true))
    }

    // Section 8.3: whatever "Kestrel" does, the name that the owner gave it does too, also when only the recogniser heard it.
    @Test
    fun theOwnersOwnNameReadsAsKestrelWhereverTheNameHasAMeaning() {
        val said = listOf(
            "Tovari.", "Tovari, open Viber.", "Hey Tovari, open Viber.", "Tovari, Tovari, open Viber.", "Tovari, wake up.", "Wake up, Tovari.",
            "Stop Tovari", "Stop Tovari, please.", "Tovari, turn off.", "Turn off, Tovari.", "Stop it, Tovari.", "Tovari, stop.", "No, Tovari, cancel the task.",
            "Never mind, Tovari.", "Tovari, update yourself.", "Stop listening, Tovari.", "Tovari, continue.", "Yes, Tovari.", "No, Tovari.", "Tovari, yes.",
            "Yes, call, Tovari.",
        )
        for (text in said) {
            val kestrel = text.replace("Tovari", "Kestrel")
            assertEquals(kestrel, Requests.withName(text, emptySet(), spotted = false, own = "tovari"))
            assertEquals(kestrel, Requests.withName(text, emptySet(), spotted = true, own = "tovari"))
        }
        for (text in listOf("Decline, Tovari.", "Tovari, answer.", "Answer on speaker, Tovari, please.")) {
            val read = Requests.withName(text, emptySet(), spotted = false, own = "tovari")
            assertEquals(text, Requests.readCall(text.replace("Tovari", "Kestrel"), spotted = false, ringing = true), Requests.readCall(read, spotted = false, ringing = true))
        }
        assertEquals(Request.HangUp, Requests.readCall(Requests.withName("Tovari, hang up.", emptySet(), spotted = false, own = "tovari"), spotted = false, ringing = false))
    }

    @Test
    fun theOwnersOwnNameStaysAWordWhereItIsNoName() {
        for (text in listOf("Call Tovari.", "Open the Tovari page.", "Search for Tovari", "I like Tovari", "Kestrel, call Tovari.", "Tovarish, open Viber.", "")) {
            assertEquals(text, Requests.withName(text, emptySet(), spotted = true, own = "tovari"))
        }
        // "Um" may stand before the name only when the spotter heard it, as before "Kestrel".
        assertEquals("Um, Tovari, open Viber.", Requests.withName("Um, Tovari, open Viber.", emptySet(), spotted = false, own = "tovari"))
        assertEquals("Um, Kestrel, open Viber.", Requests.withName("Um, Tovari, open Viber.", emptySet(), spotted = true, own = "tovari"))
    }

    @Test
    fun theOwnersOwnNameIsReadHoweverTheRecogniserWritesIt() {
        for (text in listOf("tovari, open Viber.", "TOVARI, open Viber.", "Tóvari, open Viber.")) {
            assertEquals("Kestrel, open Viber.", Requests.withName(text, emptySet(), spotted = false, own = "tovari"))
        }
        // The spotter's "stop" allows a first word one letter away, as in "Stop Kestrel".
        assertEquals("Stob Kestrel", Requests.withName("Stob Tovari", emptySet(), spotted = false, own = "tovari", stopSpotted = true))
        assertEquals("Stob Tovari", Requests.withName("Stob Tovari", emptySet(), spotted = false, own = "tovari"))
    }

    // "Just in case" must not wake a Kestrel that is called Justin.
    @Test
    fun twoWordsThatMakeTheNameTogetherNeedTheSpottersHit() {
        for ((text, name) in listOf("Just in case, open the window." to "justin", "To vari, open Viber." to "tovari", "Stop just in." to "justin")) {
            assertEquals(text, Requests.withName(text, emptySet(), spotted = false, own = name))
        }
        assertEquals("Kestrel, open Viber.", Requests.withName("To vari, open Viber.", emptySet(), spotted = true, own = "tovari"))
        assertEquals("Stop Kestrel.", Requests.withName("Stop just in.", emptySet(), spotted = true, own = "justin"))
    }

    // Every request of Kestrel's own reads the same with his name for it, also where its words hold the name themselves, as
    // in "update Kestrel". The table is the one that the requests are read from, so a new request is in this test too.
    @Test
    fun everyRequestOfKestrelsOwnReadsTheSameWithTheOwnersName() {
        val phrases = Requests.OWN_PHRASES.values.flatten() + listOf("go on now", "stop", "cancel the task", "never mind", "forget it", "stop kestrel")
        assertTrue(phrases.any { "kestrel" in it })
        fun his(kestrels: String) = Requests.withName(kestrels.replace("kestrel", "Montana", ignoreCase = true), emptySet(), spotted = false, own = "montana")
        val forms = phrases.flatMap { listOf("Kestrel, $it.", "Hey Kestrel, $it, please.", "$it, Kestrel.", "Kestrel, $it, Kestrel.") }
        for (form in forms) {
            for (afterName in listOf(false, true)) {
                val kestrels = Requests.read(form, spotted = false, afterName)
                val named = Requests.read(his(form), spotted = false, afterName)
                // "Open settings, Kestrel." is no request of Kestrel's own with either name.
                val content = kestrels is Request.Other || kestrels is Request.Task || kestrels is Request.Memory
                if (content) assertEquals(form, kestrels.javaClass, named?.javaClass) else assertEquals(form, kestrels, named)
            }
        }
        fun calls(commands: Set<String>, ringing: Boolean) {
            for (form in commands.flatMap { listOf("Kestrel, $it.", "Kestrel, $it, Kestrel.", "$it, Kestrel.") }) {
                assertEquals(form, Requests.readCall(form, spotted = false, ringing), Requests.readCall(his(form), spotted = false, ringing))
            }
        }
        calls(Requests.RINGING_COMMANDS.keys, ringing = true)
        calls(Requests.CALL_COMMANDS.keys, ringing = false)
    }

    // A new kind of request does not compile here until someone says how it reads with his name.
    private fun example(request: Request): String = when (request) {
        is Request.Task -> "Kestrel, find a hotel in Montana"
        Request.Name -> "Kestrel"
        is Request.Stop -> "Kestrel, stop"
        is Request.Remember -> "Kestrel, remember that Montana is cold"
        is Request.Forget -> "Kestrel, forget Montana"
        is Request.SaveRoutine -> "Kestrel, save that as Montana trip"
        is Request.ContinuePast -> "Kestrel, continue the conversation about Montana"
        is Request.Other -> "Open Montana maps"
        Request.WakeUp, Request.PauseListening, Request.TurnOff, is Request.OpenSettings, Request.Continue, Request.DeleteHistory, Request.CheckForUpdates,
        Request.UpdateKestrel, Request.NewConversation,
        -> "Kestrel, ${Requests.OWN_PHRASES.getValue(request).first()}"
        is Request.Call -> "Kestrel, mute"
    }

    // Only the address becomes "Kestrel": where the word is content, it stays for the agent.
    @Test
    fun theOwnersNameStaysInWhatHeAsksFor() {
        val requests = listOf(
            Request.Task(""), Request.Name, Request.Stop(true), Request.Remember("", ""), Request.Forget(""), Request.SaveRoutine(""),
            Request.ContinuePast(null), Request.Other(""), Request.HangUp,
        ) + Requests.OWN_PHRASES.keys
        for (request in requests) {
            val kestrel = example(request)
            val his = kestrel.replaceFirst("Kestrel", "Montana")
            assertEquals(kestrel, Requests.withName(his, emptySet(), spotted = false, own = "montana"))
        }
        assertEquals("Kestrel, what's the weather in Montana?", Requests.withName("Montana, what's the weather in Montana?", emptySet(), spotted = true, own = "montana"))
    }

    @Test
    fun wordsThatOnlyLookAlikeAreNotTheName() {
        assertEquals(Request.Other("Kettle on, please"), Requests.read("Kettle on, please", spotted = false))
        assertEquals(Request.Other("Nestle chocolate"), Requests.read("Nestle chocolate", spotted = true))
        assertEquals(Request.Other("Open the settings"), Requests.read("Open the settings", spotted = true))
    }

    @Test
    fun theNameOnItsOwn() {
        assertEquals(Request.Name, Requests.read("Kestrel.", spotted = false))
        assertEquals(Request.Name, Requests.read("Kestrel?", spotted = true))
    }

    @Test
    fun kestrelsOwnPhrasesWithTheName() {
        assertEquals(Request.WakeUp, Requests.read("Kestrel, wake up.", spotted = false))
        assertEquals(Request.Stop(named = true), Requests.read("Kestrel, stop.", spotted = true))
        assertEquals(Request.Stop(named = true), Requests.read("Kestrel cancel", spotted = false))
        assertEquals(Request.Stop(named = true), Requests.read("Kestrel, stop it.", spotted = false))
        assertEquals(Request.PauseListening, Requests.read("Kestrel, stop listening", spotted = false))
    }

    @Test
    fun kestrelsOwnPhrasesWithoutTheName() {
        assertEquals(Request.Stop(named = false), Requests.read("Stop.", spotted = false))
        assertEquals(Request.Stop(named = false), Requests.read("Cancel!", spotted = false))
        assertEquals(Request.PauseListening, Requests.read("Stop listening.", spotted = false))
        assertEquals(Request.TurnOff, Requests.read("Stop Kestrel.", spotted = false))
        assertEquals(Request.TurnOff, Requests.read("Stop Kestral", spotted = false))
        // The spotter also fires at the start of "Stop Kestrel".
        assertEquals(Request.TurnOff, Requests.read("Stop Kestrel.", spotted = true))
        assertEquals(Request.TurnOff, Requests.read("Stop Kes trel", spotted = true))
        assertEquals(Request.TurnOff, Requests.read("Stop Kes trel", spotted = false))
        assertEquals(Request.TurnOff, Requests.read("Stop Castro", spotted = true))
    }

    @Test
    fun wakeUpAfterTheNameMayHaveOneWrongWord() {
        // One word misheard, missing or extra, as the A71 heard "Kestrel, wake up" through the air (plan 4E).
        assertEquals(Request.WakeUp, Requests.read("Kestrel, make up.", spotted = true))
        assertEquals(Request.WakeUp, Requests.read("Kestrel, wake op.", spotted = true))
        assertEquals(Request.WakeUp, Requests.read("Kestrel, wake.", spotted = false))
        assertEquals(Request.WakeUp, Requests.read("Kestrel, wake me up, please.", spotted = true))
        assertEquals(Request.WakeUp, Requests.read("Woke up.", spotted = false, afterName = true))
        // Two words away is a near miss: a task that Kestrel does not start while it is paused (RulesTest).
        assertEquals(Request.Task("sign up.", nearWakeUp = true), Requests.read("Kestrel, sign up.", spotted = true))
        assertEquals(Request.Task("wake up the phone", nearWakeUp = true), Requests.read("Kestrel, wake up the phone", spotted = false))
        // Anything further away stays a plain task.
        assertEquals(Request.Task("make up a story."), Requests.read("Kestrel, make up a story.", spotted = true))
        assertEquals(Request.Task("call Mom."), Requests.read("Kestrel, call Mom.", spotted = true))
        assertEquals(Request.Task("No."), Requests.read("No.", spotted = false, afterName = true))
    }

    @Test
    fun stopKestrelAllowsOneMisheardWordWhenTheSpotterHeardStop() {
        // "Castro" is one sound away from "Kestrel", and "stops" one letter away from "stop" (plan 4E).
        assertEquals(Request.TurnOff, Requests.read("Stop Castro.", spotted = false, stopSpotted = true))
        assertEquals(Request.TurnOff, Requests.read("Stops Kestrel.", spotted = false, stopSpotted = true))
        assertEquals(Request.Other("Stop Castro."), Requests.read("Stop Castro.", spotted = false))
        assertEquals(Request.Other("Stops Kestrel."), Requests.read("Stops Kestrel.", spotted = false))
        // A false "stop" of the spotter turns nothing off without a word like "stop" and the name.
        assertEquals(Request.Other("Hey Castro."), Requests.read("Hey Castro.", spotted = false, stopSpotted = true))
        assertEquals(Request.Stop(named = false), Requests.read("Stop.", spotted = false, stopSpotted = true))
    }

    @Test
    fun stopAndCancelCountWithFillerWords() {
        assertEquals(Request.Stop(named = false), Requests.read("Stop, stop!", spotted = false))
        assertEquals(Request.Stop(named = false), Requests.read("Cancel that.", spotted = false))
        assertEquals(Request.Stop(named = false), Requests.read("Okay, stop.", spotted = false))
        assertEquals(Request.Stop(named = false), Requests.read("No, stop!", spotted = false))
        assertEquals(Request.Stop(named = false), Requests.read("Wait, stop!", spotted = false))
        assertEquals(Request.Stop(named = false), Requests.read("Cancel the task.", spotted = false))
        assertEquals(Request.Other("Stop the timer"), Requests.read("Stop the timer", spotted = false))
        assertEquals(Request.Other("Stop the music."), Requests.read("Stop the music.", spotted = false))
        assertEquals(Request.Other("Stop editing"), Requests.read("Stop editing", spotted = false))
        assertEquals(Request.Other("Cancel zooming."), Requests.read("Cancel zooming.", spotted = false))
        assertEquals(Request.Other("Don't stop"), Requests.read("Don't stop", spotted = false))
        assertEquals(Request.Other("Okay."), Requests.read("Okay.", spotted = false))
    }

    @Test
    fun theNameMayComeAnywhereInAStop() {
        assertEquals(Request.Stop(named = true), Requests.read("Stop it, Kestrel", spotted = false))
        assertEquals(Request.Stop(named = true), Requests.read("Cancel, Kestrel.", spotted = true))
        assertEquals(Request.Stop(named = true), Requests.read("Kestrel, cancel the task.", spotted = false))
    }

    @Test
    fun onlyAFewWordsMayComeBeforeTheName() {
        assertEquals(Request.Other("Thanks, Kestrel."), Requests.read("Thanks, Kestrel.", spotted = true))
        assertEquals(Request.Other("Open Kestrel."), Requests.read("Open Kestrel.", spotted = true))
        assertEquals(Request.Name, Requests.read("Okay Kestrel?", spotted = true))
        assertEquals(Request.Other("Chest roll, please"), Requests.read("Chest roll, please", spotted = true))
    }

    @Test
    fun aRequestAfterStopCancelsATaskFirst() {
        assertEquals(Request.Task("open Viber."), Requests.read("Stop. Kestrel, open Viber.", spotted = true))
        assertTrue(Requests.stopsFirst("Stop. Kestrel, open Viber.", spotted = true))
        assertTrue(Requests.stopsFirst("Cancel, Kestrel, open Viber.", spotted = true))
        assertTrue(Requests.stopsFirst("Stop. Kestrel, forget the gate code.", spotted = true))
        assertTrue(Requests.stopsFirst("Stop. Kestrel, open settings.", spotted = true))
        assertFalse(Requests.stopsFirst("Hey Kestrel, open Viber.", spotted = true))
        assertFalse(Requests.stopsFirst("Kestrel, open Viber.", spotted = true))
        // Only the spotter's name allows a word before it, as in read().
        assertFalse(Requests.stopsFirst("Stop. Kestrel, open Viber.", spotted = false))
    }

    @Test
    fun theNameSaidAgainIsDropped() {
        assertEquals(Request.Name, Requests.read("Kestrel? Kestrel?", spotted = false))
        assertEquals(Request.Task("open Viber"), Requests.read("Kestrel, Kestrel, open Viber", spotted = false))
    }

    @Test
    fun kestrelsOwnPhrasesMayBePolite() {
        assertEquals(Request.WakeUp, Requests.read("Kestrel, wake up, please.", spotted = false))
        assertEquals(Request.WakeUp, Requests.read("Kestrel, please wake up.", spotted = false))
        assertEquals(Request.WakeUp, Requests.read("Kestrel, wakeup.", spotted = false))
        assertEquals(Request.PauseListening, Requests.read("Stop listening, please.", spotted = false))
        assertEquals(Request.PauseListening, Requests.read("Please stop listening.", spotted = false))
        assertEquals(Request.TurnOff, Requests.read("Stop Kestrel, please.", spotted = false))
        assertEquals(Request.TurnOff, Requests.read("Stop Kestrel, please.", spotted = true))
    }

    @Test
    fun kestrelsOwnPhrasesMayEndWithTheName() {
        assertEquals(Request.WakeUp, Requests.read("Wake up, Kestrel.", spotted = false))
        assertEquals(Request.PauseListening, Requests.read("Stop listening, Kestrel.", spotted = false))
        assertEquals(Request.Other("Wake up."), Requests.read("Wake up.", spotted = false))
    }

    @Test
    fun anAnswerToYesIsReadAsTheWordsAfterTheName() {
        assertEquals(Request.WakeUp, Requests.read("Wake up.", spotted = false, afterName = true))
        assertEquals(Request.Stop(named = true), Requests.read("Stop.", spotted = false, afterName = true))
        assertEquals(Request.PauseListening, Requests.read("Stop listening.", spotted = false, afterName = true))
        assertEquals(Request.Task("Open the settings."), Requests.read("Open the settings.", spotted = false, afterName = true))
        assertEquals(Request.TurnOff, Requests.read("Stop Kestrel.", spotted = false, afterName = true))
        assertEquals(Request.Task("open Viber"), Requests.read("Kestrel, open Viber", spotted = true, afterName = true))
        assertNull(Requests.read(" ... ", spotted = false, afterName = true))
    }

    @Test
    fun turnOffAndSwitchOffAfterTheNameTurnKestrelOff() {
        assertEquals(Request.TurnOff, Requests.read("Kestrel, turn off.", spotted = false))
        assertEquals(Request.TurnOff, Requests.read("Kestrel, switch off, please.", spotted = true))
        assertEquals(Request.Task("turn off the wifi."), Requests.read("Kestrel, turn off the wifi.", spotted = false))
        assertEquals(Request.Other("Turn off."), Requests.read("Turn off.", spotted = false))
    }

    @Test
    fun aBareTurnOffInAnAnswerToYesIsATask() {
        // The answer is held for 1.5 s of silence, but a longer pause still splits it, so the owner may still be saying
        // what to turn off.
        assertEquals(Request.Task("Turn off."), Requests.read("Turn off.", spotted = false, afterName = true))
        assertEquals(Request.Task("Switch off, please."), Requests.read("Switch off, please.", spotted = false, afterName = true))
        assertEquals(Request.TurnOff, Requests.read("Kestrel, turn off.", spotted = true, afterName = true))
        assertEquals(Request.TurnOff, Requests.read("Turn off, Kestrel.", spotted = false, afterName = true))
    }

    @Test
    fun turnOffMayEndWithTheName() {
        assertEquals(Request.TurnOff, Requests.read("Turn off, Kestrel.", spotted = false))
        assertEquals(Request.TurnOff, Requests.read("Switch off, please, Kestrel.", spotted = false))
        assertEquals(Request.Other("Turn off the wifi, Kestrel."), Requests.read("Turn off the wifi, Kestrel.", spotted = false))
    }

    @Test
    fun kestrelsSettingsOpenWithTheirOwnPhrases() {
        assertEquals(Request.OpenSettings, Requests.read("Kestrel, open settings.", spotted = false))
        assertEquals(Request.OpenSettings, Requests.read("Kestrel, open your settings, please.", spotted = true))
        assertEquals(Request.OpenSettings, Requests.read("Kestrel settings", spotted = false))
        assertEquals(Request.OpenSettings, Requests.read("Open settings.", spotted = false, afterName = true))
        assertEquals(Request.OpenSettings, Requests.read("Stop. Kestrel, open settings.", spotted = true))
        // The owner may mean Android's settings, so these stay a task and an instant command.
        assertEquals(Request.Task("open the settings."), Requests.read("Kestrel, open the settings.", spotted = false))
        assertEquals(Request.Other("Open settings."), Requests.read("Open settings.", spotted = false))
    }

    @Test
    fun anAnswerToYesMayCallItOff() {
        assertEquals(Request.Stop(named = true), Requests.read("Never mind.", spotted = false, afterName = true))
        assertEquals(Request.Stop(named = true), Requests.read("Forget it, please.", spotted = false, afterName = true))
        assertEquals(Request.Stop(named = true), Requests.read("Nothing.", spotted = false, afterName = true))
        assertEquals(Request.Stop(named = true), Requests.read("Kestrel, never mind.", spotted = true, afterName = true))
        assertEquals(Request.Stop(named = true), Requests.read("Never mind, Kestrel.", spotted = false, afterName = true))
        // "Kestrel, forget [fact]" is a command of its own (Appendix A; design D2 of sub-project 5).
        assertEquals(Request.Forget("the milk"), Requests.read("Forget the milk.", spotted = false, afterName = true))
        // Only an answer to "Yes?" is called off this way.
        assertEquals(Request.Task("never mind."), Requests.read("Kestrel, never mind.", spotted = false))
        assertEquals(Request.Other("Never mind."), Requests.read("Never mind.", spotted = false))
        assertEquals(Request.Other("Never mind, Kestrel."), Requests.read("Never mind, Kestrel.", spotted = false))
    }

    @Test
    fun anAnswerThatCallsItOffMayHaveAFewMoreWords() {
        for (answer in listOf("No, never mind.", "Oh, never mind.", "Ah, forget it.", "Never mind, thanks.", "Nothing, thanks.")) {
            assertEquals(answer, Request.Stop(named = true), Requests.read(answer, spotted = false, afterName = true))
        }
        assertEquals(Request.Stop(named = true), Requests.read("Oh no, nothing, thank you.", spotted = false, afterName = true))
        assertEquals(Request.Stop(named = true), Requests.read("No, never mind, Kestrel.", spotted = false, afterName = true))
        assertEquals(Request.Stop(named = true), Requests.read("Kestrel, no, forget it.", spotted = true, afterName = true))
        assertEquals(Request.Forget("the milk, thanks"), Requests.read("Forget the milk, thanks.", spotted = false, afterName = true))
        assertEquals(Request.Task("No."), Requests.read("No.", spotted = false, afterName = true))
        assertEquals(Request.Other("No, never mind."), Requests.read("No, never mind.", spotted = false))
    }

    @Test
    fun theCommandsWhileACallRings() {
        assertEquals(Request.Answer(speaker = false), Requests.readCall("Answer.", spotted = false, ringing = true))
        assertEquals(Request.Answer(speaker = false), Requests.readCall("Kestrel, answer, please.", spotted = true, ringing = true))
        assertEquals(Request.Answer(speaker = true), Requests.readCall("Answer on speaker.", spotted = false, ringing = true))
        assertEquals(Request.Answer(speaker = true), Requests.readCall("Answer on the speaker, Kestrel.", spotted = false, ringing = true))
        assertEquals(Request.Decline, Requests.readCall("Decline now.", spotted = false, ringing = true))
        // As in read(): one short word may come before a name that the spotter heard, and a polite word after a name.
        assertEquals(Request.Answer(speaker = false), Requests.readCall("Hey Kestrel, answer.", spotted = true, ringing = true))
        assertEquals(Request.Decline, Requests.readCall("Decline, Kestrel, please.", spotted = false, ringing = true))
    }

    @Test
    fun theCommandsDuringACall() {
        assertEquals(Request.HangUp, Requests.readCall("Kestrel, hang up.", spotted = false, ringing = false))
        assertEquals(Request.Mute, Requests.readCall("Kestrel, mute.", spotted = true, ringing = false))
        assertEquals(Request.Speaker, Requests.readCall("Hey Kestrel, speaker, please.", spotted = true, ringing = false))
    }

    @Test
    fun duringACallTheCommandsMustStartWithTheName() {
        // The caller can be heard through the speaker, so a command without the name first is ignored (section 8.7).
        assertNull(Requests.readCall("Hang up.", spotted = false, ringing = false))
        assertNull(Requests.readCall("Mute.", spotted = false, ringing = false))
        assertNull(Requests.readCall("Speaker, please.", spotted = false, ringing = false))
        assertNull(Requests.readCall("Hang up, Kestrel.", spotted = false, ringing = false))
    }

    @Test
    fun everythingElseIsNoCallCommand() {
        assertNull(Requests.readCall("Hang up.", spotted = false, ringing = true))
        assertNull(Requests.readCall("Answer.", spotted = false, ringing = false))
        assertNull(Requests.readCall("Answer the phone and say that I'm busy.", spotted = false, ringing = true))
        assertNull(Requests.readCall("Kestrel.", spotted = true, ringing = true))
        assertNull(Requests.readCall("", spotted = false, ringing = true))
    }

    @Test
    fun aTranscriptWithoutWordsIsNothing() {
        assertNull(Requests.read("", spotted = false))
        assertNull(Requests.read(" ... ", spotted = true))
        assertNull(Requests.read("'", spotted = false))
    }

    @Test
    fun theOwnersWordsAreNotPrinted() {
        assertEquals("Task(17 characters)", Request.Task("open the settings").toString())
        assertEquals("Other(11 characters)", Request.Other("Scroll down").toString())
        assertEquals("ContinuePast(6 characters)", Request.ContinuePast("dinner").toString())
        assertEquals("ContinuePast(no topic)", Request.ContinuePast(null).toString())
    }

    @Test
    fun continueAfterTheNameEndsAHandOver() {
        assertEquals(Request.Continue, Requests.read("Kestrel, continue.", spotted = false))
        assertEquals(Request.Continue, Requests.read("Kestrel, continue, please", spotted = true))
        assertEquals(Request.Continue, Requests.read("Continue.", spotted = false, afterName = true))
        // "Go on now" ends a wait for a time early; "go on" alone may ask for more of an answer.
        assertEquals(Request.Continue, Requests.read("Kestrel, go on now, please.", spotted = false))
        assertEquals(InputIntent.Continue, Requests.typed("Go on now"))
        assertEquals(Request.Task("go on"), Requests.read("Kestrel, go on", spotted = false))
        assertEquals(Request.Task("continue the video"), Requests.read("Kestrel, continue the video", spotted = false))
        assertEquals(Request.Other("Continue"), Requests.read("Continue", spotted = false))
    }

    @Test
    fun kestrelsOwnRequestsForTheHistoryAndTheMemory() {
        for (text in listOf("Kestrel, delete history", "Kestrel, delete the history.", "Kestrel, delete my history", "Kestrel, clear history")) {
            assertEquals(text, Request.DeleteHistory, Requests.read(text, spotted = false))
        }
        assertEquals(Request.Remember("my locker", "number 12"), Requests.read("Kestrel, remember that my locker is number 12.", spotted = false))
        assertEquals(Request.Forget("my locker"), Requests.read("Kestrel, forget my locker!", spotted = false))
        assertEquals(Request.SaveRoutine("Morning news"), Requests.read("Kestrel, save that as Morning news", spotted = false))
        assertEquals(Request.SaveRoutine("test routine"), Requests.read("Save this as test routine.", spotted = false, afterName = true))
        // Forms that are no memory request stay tasks.
        assertEquals(Request.Task("remember to buy milk"), Requests.read("Kestrel, remember to buy milk", spotted = false))
        assertEquals(Request.Task("remember that is fine"), Requests.read("Kestrel, remember that is fine", spotted = false))
        assertEquals(Request.Task("forget it"), Requests.read("Kestrel, forget it", spotted = false))
        assertEquals(Request.Task("delete the history of Chrome"), Requests.read("Kestrel, delete the history of Chrome", spotted = false))
    }

    // D57: only the whole request is Kestrel's own; the updates of other apps and of the phone stay tasks.
    @Test
    fun kestrelsOwnRequestsForItsUpdate() {
        for (text in listOf("Kestrel, check for updates.", "Kestrel, check for an update, please")) {
            assertEquals(text, Request.CheckForUpdates, Requests.read(text, spotted = false))
        }
        for (text in listOf("Kestrel, update yourself!", "Kestrel, update Kestrel")) assertEquals(text, Request.UpdateKestrel, Requests.read(text, spotted = false))
        assertEquals(Request.CheckForUpdates, Requests.read("Check for updates.", spotted = false, afterName = true))
        assertEquals(InputIntent.CheckForUpdates, Requests.typed("check for updates"))
        assertEquals(InputIntent.UpdateKestrel, Requests.typed("Kestrel, update yourself"))
        for (task in listOf("check for updates in the Play Store", "check for system updates", "update WhatsApp")) {
            assertEquals(Request.Task(task), Requests.read("Kestrel, $task", spotted = false))
        }
        assertEquals(Request.Other("Check for updates"), Requests.read("Check for updates", spotted = false))
    }

    @Test
    fun turnOffAloneTurnsKestrelOffInTheFollowUpWindowButNotAfterYes() {
        assertEquals(Request.TurnOff, Requests.read("Turn off.", spotted = false, afterName = true, followUp = true))
        assertEquals(Request.TurnOff, Requests.read("switch off", spotted = false, afterName = true, followUp = true))
        assertEquals(Request.PauseListening, Requests.read("Stop listening.", spotted = false, afterName = true, followUp = true))
        assertEquals(Request.Task("turn off the lights"), Requests.read("turn off the lights", spotted = false, afterName = true, followUp = true))
        // After "Yes?" the owner may not have finished (plan 4E).
        assertEquals(Request.Task("Turn off."), Requests.read("Turn off.", spotted = false, afterName = true))
    }

    @Test
    fun aNewConversationIsKestrelsOwnRequest() {
        for (said in listOf("Kestrel, new conversation.", "Kestrel, start a new conversation, please")) {
            assertEquals(said, Request.NewConversation, Requests.read(said, spotted = false))
        }
        assertEquals(Request.Task("open a new conversation with Ana"), Requests.read("Kestrel, open a new conversation with Ana", spotted = false))
    }

    @Test
    fun continuingAPastConversationTakesItsTopicInTheOwnersWords() {
        assertEquals(Request.ContinuePast("the Trip to Rome"), Requests.read("Kestrel, continue the conversation about the Trip to Rome.", spotted = false))
        assertEquals(Request.ContinuePast("dinner"), Requests.read("Kestrel, go back to our conversation about dinner", spotted = false))
        assertEquals(Request.ContinuePast(null), Requests.read("Kestrel, continue our conversation", spotted = false))
        assertEquals(Request.Continue, Requests.read("Kestrel, continue", spotted = false))
        assertEquals(Request.Task("continue the conversation with Ana"), Requests.read("Kestrel, continue the conversation with Ana", spotted = false))
        assertEquals(InputIntent.ContinuePast("dinner"), Requests.intent(Request.ContinuePast("dinner")))
        assertEquals(InputIntent.NewConversation, Requests.intent(Request.NewConversation))
    }

    @Test
    fun aTypedTextIsACommandUnlessItIsOneOfKestrelsOwnRequests() {
        assertEquals(InputIntent.Command("Open Viber"), Requests.typed("Open Viber"))
        assertEquals(InputIntent.Command("open Viber"), Requests.typed("Kestrel, open Viber"))
        assertEquals(InputIntent.NewConversation, Requests.typed("new conversation"))
        assertEquals(InputIntent.Continue, Requests.typed("continue"))
        assertEquals(InputIntent.DeleteHistory, Requests.typed("Delete history"))
        assertEquals(InputIntent.Stop, Requests.typed("stop"))
        assertEquals(InputIntent.Remember("the gate code", "blue"), Requests.typed("remember that the gate code is blue"))
        // The voice's own requests are no request of a typed text.
        assertEquals(InputIntent.Command("stop listening"), Requests.typed("stop listening"))
        assertNull(Requests.typed("  ... "))
    }

    @Test
    fun aTypedTextKeepsTheWordsThatOnlyTheVoiceReads() {
        // "Never mind", "forget it" and "nothing" end only the voice's wait after "Yes?"; typed, they are the owner's
        // words, such as the answer to a goal's question (design 12.2 of sub-project 7).
        assertEquals(InputIntent.Command("Nothing"), Requests.typed("Nothing"))
        assertEquals(InputIntent.Command("No, never mind"), Requests.typed("No, never mind"))
        assertEquals(InputIntent.Command("forget it"), Requests.typed("Kestrel, forget it"))
        assertEquals(InputIntent.Command("wake up"), Requests.typed("wake up"))
        assertEquals(InputIntent.Command("Turn off"), Requests.typed("Turn off"))
        assertEquals(InputIntent.Command("open settings"), Requests.typed("Kestrel, open settings"))
    }

    @Test
    fun aTypedTextTakesOnlyTheExactNameAsTheName() {
        assertEquals(InputIntent.Command("Kestrels are birds, show me pictures"), Requests.typed("Kestrels are birds, show me pictures"))
        assertEquals(InputIntent.Command("Kester, new conversation"), Requests.typed("Kester, new conversation"))
        assertEquals(InputIntent.Command("Kestler, stop"), Requests.typed("Kestler, stop"))
        assertEquals(InputIntent.Command("Kes trel, stop"), Requests.typed("Kes trel, stop"))
        assertEquals(InputIntent.NewConversation, Requests.typed("KESTREL: new conversation"))
        assertEquals(InputIntent.Stop, Requests.typed("Stop it, Kestrel!"))
    }
}
