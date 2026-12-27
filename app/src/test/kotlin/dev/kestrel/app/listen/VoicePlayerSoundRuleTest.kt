package dev.kestrel.app.listen

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.voice.Synthesizer
import dev.kestrel.voice.speak.Spoke
import dev.kestrel.voice.speak.VoicePlayer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Spec 8.4: the phone's sound is read again right before the words play, after every wait and the synthesis. */
@RunWith(RobolectricTestRunner::class)
class VoicePlayerSoundRuleTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Volatile
    private var may = true

    // The headset goes while the voice makes the sound of [text].
    private fun player(unplugsAt: String) = VoicePlayer(
        context,
        object : Synthesizer {
            override val sampleRate = 16_000

            override fun synthesize(text: String): FloatArray {
                if (text == unplugsAt) may = false
                return FloatArray(160)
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

    @Test
    fun anAnswerWithoutARuleStillPlays() {
        val player = player(unplugsAt = "Done.")

        spoke(player, "Done.") { true }

        assertEquals(listOf("Done."), player.recent().map { it.text })
    }
}
