package dev.kestrel.app.listen

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.voice.Synthesizer
import dev.kestrel.voice.speak.Cue
import dev.kestrel.voice.speak.Spoke
import dev.kestrel.voice.speak.VoicePlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What a reply plays and how it ends (spec 8.4 and 12.4), with a voice that makes no sound of a Chinese character, as Kokoro. */
@RunWith(RobolectricTestRunner::class)
class VoicePlayerReplyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Volatile
    private var may = true

    // The headset goes while the voice makes the sound of [unplugsAt].
    private fun player(unplugsAt: String? = null, onSynthesis: (String) -> Unit = {}) = VoicePlayer(
        context,
        object : Synthesizer {
            override val sampleRate = 16_000

            override fun synthesize(text: String): FloatArray {
                if (text == unplugsAt) may = false
                onSynthesis(text)
                return if (text.any { it in '\u4e00'..'\u9fff' }) FloatArray(0) else FloatArray(160)
            }

            override fun close() = Unit
        },
    )

    private fun spoke(player: VoicePlayer, text: String, rule: () -> Boolean): Spoke =
        runBlocking { withTimeout(20_000) { player.speak(text, rule).await() } }

    @Test
    fun aHeadsetThatGoesDuringTheSynthesisKeepsKestrelQuiet() {
        val player = player(unplugsAt = "Done.")

        assertEquals(Spoke.REFUSED, spoke(player, "Done.") { may })
        assertTrue(player.recent().isEmpty())
    }

    // Spec 12.4: the owner did not hear the name or the line, so his yes covers neither.
    @Test
    fun aReplyOfWhichTheVoiceLeavesAPartOutIsSpokenOnlyPartly() {
        for (text in listOf("Send to \u738b\u5c0f\u660e on Viber: 'Hi'?", "Send to Ana on Viber: 'I quit.\n\ud83d\udc94'?", "\ud83d\udc94")) {
            assertEquals(text, Spoke.PARTLY, spoke(player(), text) { true })
        }
        // Punctuation alone says nothing.
        for (text in listOf("Send to Ana on Viber: 'Hi'?", "Send to Ana on Viber: 'Hi.\n'?", "\u2026")) {
            assertEquals(text, Spoke.FINISHED, spoke(player(), text) { true })
        }
    }

    // Spec 8.4: a sound without words comes at once, also while the voice still loads, and leaves nothing for the echo filter.
    @Test
    fun aSoundAloneNeedsNoVoiceAndNoWords() {
        val player = VoicePlayer(context, CompletableDeferred())

        assertEquals(Spoke.FINISHED, runBlocking { withTimeout(20_000) { player.speak("", cue = Cue.HEARD).await() } })
        assertTrue(player.recent().isEmpty())
    }

    @Test
    fun aSoundFollowsTheRuleOfItsWords() {
        val player = player()

        assertEquals(Spoke.REFUSED, runBlocking { withTimeout(20_000) { player.speak("", { false }, Cue.DONE).await() } })
        assertEquals(Spoke.REFUSED, runBlocking { withTimeout(20_000) { player.speak("Done.", { false }, Cue.DONE).await() } })
        assertTrue(player.recent().isEmpty())
    }

    // Spec 8.4: pulling the earbuds out stops every reply, so that the rest never comes from the loudspeaker.
    @Test
    fun aHeadsetThatGoesDuringAReplyStopsItAndTheNextReplyPlays() {
        val second = CountDownLatch(1)
        val unplugged = CountDownLatch(1)
        val player = player { text ->
            if (text == "Two.") {
                second.countDown()
                unplugged.await(20, TimeUnit.SECONDS)
            }
        }

        val reply = player.speak("One. Two. Three.")
        assertTrue(second.await(20, TimeUnit.SECONDS))
        context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        unplugged.countDown()

        assertEquals(Spoke.INTERRUPTED, runBlocking { withTimeout(20_000) { reply.await() } })
        assertTrue(player.recent().none { it.text == "Two." })
        assertEquals(Spoke.FINISHED, spoke(player, "Four.") { true })
        val left = shadowOf(context as Application).registeredReceivers.filter { it.intentFilter.hasAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY) }
        assertTrue("the player still listens for the headset", left.isEmpty())
    }

    @Test
    fun anAnswerWithoutARuleStillPlays() {
        val player = player(unplugsAt = "Done.")

        spoke(player, "Done.") { true }

        assertEquals(listOf("Done."), player.recent().map { it.text })
    }
}
