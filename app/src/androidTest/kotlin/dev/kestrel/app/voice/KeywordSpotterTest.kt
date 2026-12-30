package dev.kestrel.app.voice

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.app.voice.VoiceTests.frames
import dev.kestrel.app.voice.VoiceTests.graph
import dev.kestrel.app.voice.VoiceTests.log
import dev.kestrel.app.voice.VoiceTests.speech
import dev.kestrel.app.voice.VoiceTests.voice
import dev.kestrel.voice.Keyword
import dev.kestrel.voice.KeywordSpotter
import dev.kestrel.voice.OwnNames
import dev.kestrel.voice.SAMPLE_RATE
import dev.kestrel.voice.SpokenName
import dev.kestrel.voice.models.Engine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeywordSpotterTest {
    @Before
    fun needsTheModels() = VoiceTests.assumeModels(Engine.KWS, Engine.TTS)

    private fun heard(spotter: KeywordSpotter, text: String): List<Keyword> = frames(speech(text), spotter::accept).map { it.keyword }

    @Test
    fun itHearsItsKeywords() = runBlocking {
        val started = SystemClock.elapsedRealtime()
        graph.voice.keywordSpotter().use { spotter ->
            log("keyword spotter: loaded in ${SystemClock.elapsedRealtime() - started} ms")

            // One spotter hears the phrases one after another, as it hears the microphone.
            assertEquals(listOf(Keyword.KESTREL), heard(spotter, "Kestrel, open the settings."))
            assertEquals(listOf(Keyword.KESTREL), heard(spotter, "Hey Kestrel, what is the weather?"))
            assertEquals(listOf(Keyword.STOP), heard(spotter, "Stop."))
            assertEquals(listOf(Keyword.CANCEL), heard(spotter, "Cancel that."))
        }
    }

    @Test
    fun itIgnoresOtherSpeech() = runBlocking {
        graph.voice.keywordSpotter().use { spotter ->
            val others = listOf(
                "Scroll down and tap the blue button.", "Chest roll and a pastry, please.", "Open Viber and message Zoran.", "Nest roll.",
                "Castle tour starts at ten.", "Crystal clear water.",
            )
            for (text in others) {
                assertEquals(text, emptyList<Keyword>(), heard(spotter, text))
            }
        }
    }

    // An unknown word piece would end the process while the spotter loads.
    @Test
    fun theOwnersSpellingsCountAndAnUnknownWordPieceIsLeftOut() = runBlocking {
        val name = SpokenName(listOf("▁K ES S ▁STILL", "▁K ZZZ L", "Kestrel"))
        graph.voice.keywordSpotter().use { assertEquals(emptyList<Keyword>(), heard(it, "Kess till.")) }
        graph.voice.keywordSpotter(names = listOf(name)).use { assertEquals(listOf(Keyword.KESTREL), heard(it, "Kess till.")) }
    }

    // Spec 8.2: the owner's own name for Kestrel counts beside "Kestrel", a suggested one and one that nobody measured.
    @Test
    fun theOwnersOwnNameCountsBesideKestrel() = runBlocking {
        // The same audio for both spotters, because the voice says "Stop." a little differently each time.
        val others = listOf("Kestrel, open the settings.", "Stop.", "Cancel that.", "Scroll down and tap the blue button.").map(::speech)
        fun KeywordSpotter.heard(audio: FloatArray) = frames(audio, ::accept).map { it.keyword }
        for (name in OwnNames.SUGGESTED + "tovari") {
            val named = speech("$name, open the settings.")
            val without = graph.voice.keywordSpotter().use { spotter ->
                assertEquals(name, emptyList<Keyword>(), spotter.heard(named))
                others.map { spotter.heard(it) }
            }
            graph.voice.keywordSpotter(names = listOf(SpokenName(), SpokenName(own = name))).use { spotter ->
                assertEquals(name, listOf(Keyword.KESTREL), spotter.heard(named))
                assertEquals("Another name than \"$name\" changed", without, others.map { spotter.heard(it) })
            }
        }
    }

    @Test
    fun aHitComesSoonAfterTheKeyword() = runBlocking {
        graph.voice.keywordSpotter().use { spotter ->
            val audio = speech("Stop.")
            val hit = frames(audio, spotter::accept).single()
            // speech() puts 0.5 s of silence before the voice.
            val voiceEnd = 0.5f + voice("Stop.").size / SAMPLE_RATE.toFloat()
            log("keyword spotter: the hit came ${"%.2f".format(hit.seconds - voiceEnd)} s after the end of the voice")

            // The word starts after 0.5 s of silence, and the audio ends 1 s after the voice.
            assertTrue("${hit.seconds} s", hit.seconds in 0.5f..audio.size / SAMPLE_RATE.toFloat())
        }
    }
}
