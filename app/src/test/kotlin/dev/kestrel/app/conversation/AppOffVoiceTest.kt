package dev.kestrel.app.conversation

import dev.kestrel.voice.VoiceOptions
import dev.kestrel.voice.speak.Spoke
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kestrel's voice with listening off, and the one stop rule for it (design 10.6 and 11 of sub-project 7; plan 7F). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppOffVoiceTest {
    private val voice = FakeVoice()
    private var loads = 0
    private var speed = 1f
    private var mayTalk = true
    private var loading: CompletableDeferred<Unit>? = null
    private var loadFailure: Exception? = null
    private var applying: CompletableDeferred<Unit>? = null
    private val reports = mutableListOf<Pair<String, Throwable>>()

    // The voice's closes that had happened each time that the own voice reported its closed voice.
    private val released = mutableListOf<Int>()

    private fun TestScope.offVoice(playback: (LoadedVoice) -> LoadedVoice = { it }) = AppOffVoice(
        load = {
            loads++
            loading?.await()
            loadFailure?.let { throw it }
            voice
        },
        options = { VoiceOptions(speed = speed) },
        foreground = { block ->
            applying?.await()
            block()
        },
        scope = backgroundScope,
        report = { what, error -> reports += what to error },
        idleMillis = IDLE_MILLIS,
        playback = playback,
        voiceClosed = { released += voice.closes },
        mayTalk = { mayTalk },
    )

    // The idle unload runs in the background scope, so the test lets its time pass and runs what is due.
    private fun TestScope.afterIdle() {
        advanceTimeBy(IDLE_MILLIS + 1)
        runCurrent()
    }

    @Test
    fun theIdleUnloadReleasesTheVoicesMemoryAfterItsClose() = runTest {
        val offVoice = offVoice()
        voice.finishes = true
        offVoice.speak("Done.", offVoice.mark(offVoice.stops))
        assertTrue(released.isEmpty())

        afterIdle()

        // Design spec, section 8.5: the closed voice's memory goes back to the system, after the close.
        assertEquals(listOf(1), released)
    }

    // Spec 8.9: progress is dropped while the voice is not loaded, which loads beside it for the next words, and while it speaks.
    @Test
    fun wordsForNowAreDroppedUnlessTheVoiceIsLoadedAndFree() = runTest {
        val offVoice = offVoice()
        voice.finishes = true
        loading = CompletableDeferred()
        val dropped = launch { offVoice.speakNow("Opening Keep", offVoice.mark(offVoice.stops)) }
        runCurrent()
        val waited = !dropped.isCompleted
        loading!!.complete(Unit)
        runCurrent()
        assertFalse(waited)
        assertEquals(1, loads)
        assertTrue(voice.spoken.isEmpty())

        offVoice.speakNow("Opening the note", offVoice.mark(offVoice.stops))
        assertEquals(listOf("Opening the note"), voice.spoken)

        voice.finishes = false
        val reply = launch { offVoice.speak("Done.", offVoice.mark(offVoice.stops)) }
        runCurrent()
        offVoice.speakNow("Saving the note", offVoice.mark(offVoice.stops))
        assertEquals(listOf("Opening the note", "Done."), voice.spoken)
        reply.cancel()
        runCurrent()
        afterIdle()
        assertEquals(1, voice.closes)
    }

    // Spec 8.4: the phone went silent, or a call came, while the voice loaded.
    @Test
    fun aReplyIsNotSaidWhenThePhoneMayNoLongerSoundAtItsStart() = runTest {
        val offVoice = offVoice()
        loading = CompletableDeferred()
        val speaking = launch { offVoice.speak("Done.", offVoice.mark(offVoice.stops)) }
        runCurrent()

        mayTalk = false
        loading!!.complete(Unit)
        runCurrent()

        assertTrue(speaking.isCompleted)
        assertTrue(voice.spoken.isEmpty())
    }

    // Spec 8.4: the headset went while the voice loaded for words that only it may get.
    @Test
    fun aReplysOwnRuleIsReadAtItsStartToo() = runTest {
        val offVoice = offVoice()
        voice.finishes = true
        loading = CompletableDeferred()
        var headset = true
        val speaking = launch { offVoice.speak("The task is done.", offVoice.mark(offVoice.stops)) { headset } }
        runCurrent()

        headset = false
        loading!!.complete(Unit)
        runCurrent()

        assertTrue(speaking.isCompleted)
        assertTrue(voice.spoken.isEmpty())
    }

    // Spec 8.4: the loaded voice reads the speed at each reply, so a new speed needs no new load.
    @Test
    fun aNewSpeedKeepsTheLoadedVoice() = runTest {
        val offVoice = offVoice()
        voice.finishes = true
        offVoice.speak("Done.", offVoice.mark(offVoice.stops))
        speed = 1.3f
        offVoice.speak("Saved.", offVoice.mark(offVoice.stops))

        assertEquals(1, loads)
        assertEquals(listOf("Done.", "Saved."), voice.spoken)
    }

    @Test
    fun aVoiceWhoseCloseFailsIsReportedAndItsMemoryIsStillReleased() = runTest {
        val offVoice = offVoice()
        voice.finishes = true
        voice.closeFailure = IllegalStateException("The audio track did not release")
        offVoice.speak("Done.", offVoice.mark(offVoice.stops))

        afterIdle()

        assertEquals(listOf("Closing Kestrel's voice with listening off"), reports.map { it.first })
        assertTrue(reports.single().second is IllegalStateException)
        assertEquals(listOf(1), released)
    }

    @Test
    fun aVoiceThatFailsToLoadIsReportedAndWhatItFreedIsReleased() = runTest {
        val offVoice = offVoice()
        loadFailure = IllegalStateException("Kokoro could not load")

        offVoice.speak("Done.", offVoice.mark(offVoice.stops))

        assertEquals(listOf("Loading Kestrel's voice with listening off"), reports.map { it.first })
        // Nothing was loaded to close, but the failed load may have freed a part of the voice.
        assertEquals(listOf(0), released)
        afterIdle()
        assertEquals(listOf(0), released)
    }

    @Test
    fun aStopWhileTheVoiceLoadsKeepsTheReplyFromStarting() = runTest {
        val offVoice = offVoice()
        loading = CompletableDeferred()
        val speaking = launch { offVoice.speak("Done.", offVoice.mark(offVoice.stops)) }
        runCurrent()

        offVoice.stop()
        loading!!.complete(Unit)
        runCurrent()

        assertTrue(speaking.isCompleted)
        assertEquals(emptyList<String>(), voice.spoken)
        // The stop held only the reply that was asked for before it.
        voice.finishes = true
        offVoice.speak("Sent.", offVoice.mark(offVoice.stops))
        assertEquals(listOf("Sent."), voice.spoken)
        assertEquals(1, loads)
    }

    // The voice channel reads the count when the words come and checks it before their turn; a Stop that comes after that
    // check, before the voice starts, still keeps them unspoken, because the voice judges them by the count that they carry.
    @Test
    fun aStopAfterTheWordsCameKeepsThemUnspokenAlsoBeforeTheVoiceStarts() = runTest {
        val offVoice = offVoice()
        voice.finishes = true
        val came = offVoice.stops

        offVoice.stop()
        offVoice.speak("Done.", offVoice.mark(came))

        assertEquals(emptyList<String>(), voice.spoken)
    }

    @Test
    fun aStopWhileTheServiceTakesMediaPlaybackKeepsTheReplyFromStarting() = runTest {
        val offVoice = offVoice()
        applying = CompletableDeferred()
        val speaking = launch { offVoice.speak("Done.", offVoice.mark(offVoice.stops)) }
        runCurrent()

        offVoice.stop()
        applying!!.complete(Unit)
        runCurrent()

        assertTrue(speaking.isCompleted)
        assertEquals(emptyList<String>(), voice.spoken)
        afterIdle()
        assertEquals(1, voice.closes)
    }

    @Test
    fun aStopEndsTheReplyThatPlaysAndTheVoiceUnloadsOnceIdle() = runTest {
        val offVoice = offVoice()
        val speaking = launch { offVoice.speak("Done.", offVoice.mark(offVoice.stops)) }
        runCurrent()
        assertEquals(listOf("Done."), voice.spoken)

        offVoice.stop()
        runCurrent()

        assertTrue(speaking.isCompleted)
        assertEquals(1, voice.stops)
        assertEquals(0, voice.closes)
        afterIdle()
        assertEquals(1, voice.closes)
    }

    // Plan 7F: turning Kestrel on is a switch of voice, not a stop: words whose mark came before it do not start, also while
    // they wait for mediaPlayback, and go back for the voice session (false); it does not count in the stops, so words that
    // the voice channel marks after it are spoken.
    @Test
    fun turningKestrelOnGivesTheWordsThatHaveNotStartedBack() = runTest {
        val offVoice = offVoice()
        applying = CompletableDeferred()
        val came = offVoice.stops
        val speaking = async { offVoice.speak("Done.", offVoice.mark(came)) }
        runCurrent()

        offVoice.endSpeech()
        applying!!.complete(Unit)
        runCurrent()

        assertFalse(speaking.await())
        assertEquals(emptyList<String>(), voice.spoken)
        assertEquals(came, offVoice.stops)
        voice.finishes = true
        assertTrue(offVoice.speak("Sent.", offVoice.mark(came)))
        assertEquals(listOf("Sent."), voice.spoken)
    }

    // The device tests' playback (AppGraph.ownVoicePlayback): a reply plays on the voice that it gives, and a stop ends the
    // reply there.
    @Test
    fun aReplyPlaysOnItsPlaybackAndAStopEndsItThere() = runTest {
        val playback = FakeVoice()
        val offVoice = offVoice { playback }
        val speaking = launch { offVoice.speak("Done.", offVoice.mark(offVoice.stops)) }
        runCurrent()
        assertEquals(listOf("Done."), playback.spoken)

        offVoice.stop()
        runCurrent()

        assertTrue(speaking.isCompleted)
        assertEquals(1, playback.stops)
    }

    // The owner's typed answer to a question cancels the question's spoken copy (ConversationOwner.race): its words end, and
    // the voice still unloads.
    @Test
    fun aCancelledReplyEndsAndTheVoiceUnloadsOnceIdle() = runTest {
        val offVoice = offVoice()
        val speaking = launch { offVoice.speak("Shall I send it to Mila?", offVoice.mark(offVoice.stops)) }
        runCurrent()

        speaking.cancel()
        runCurrent()

        assertEquals(1, voice.stops)
        afterIdle()
        assertEquals(1, voice.closes)
    }

    // A failure is reported by its class only (the privacy rule), and the words stay on the bar.
    @Test
    fun aVoiceThatFailsToSpeakIsReportedAndUnloadsOnceIdle() = runTest {
        val offVoice = offVoice()
        voice.failure = IllegalStateException("The audio output failed")

        offVoice.speak("Done.", offVoice.mark(offVoice.stops))

        assertEquals(1, reports.size)
        assertTrue(reports.single().second is IllegalStateException)
        afterIdle()
        assertEquals(1, voice.closes)
    }

    private class FakeVoice : LoadedVoice {
        val spoken = mutableListOf<String>()
        var stops = 0
        var closes = 0
        var failure: Exception? = null
        var closeFailure: Exception? = null

        // While false, a reply plays until stop() ends it.
        var finishes = false
        private var playing: CompletableDeferred<Spoke>? = null

        override fun speak(text: String, may: () -> Boolean): Deferred<Spoke> {
            spoken += text
            val reply = CompletableDeferred<Spoke>()
            val failed = failure
            when {
                failed != null -> reply.completeExceptionally(failed)
                finishes -> reply.complete(Spoke.FINISHED)
                else -> playing = reply
            }
            return reply
        }

        override fun stop() {
            stops++
            playing?.complete(Spoke.STOPPED)
            playing = null
        }

        override suspend fun close() {
            closes++
            closeFailure?.let { throw it }
        }
    }

    private companion object {
        const val IDLE_MILLIS = 30_000L
    }
}
