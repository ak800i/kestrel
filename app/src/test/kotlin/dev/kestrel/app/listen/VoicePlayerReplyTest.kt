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

/** What a reply plays and how it ends (spec 8.4 and 12.4), with a voice that makes no sound of a Chinese character, as Kokoro. */
@RunWith(RobolectricTestRunner::class)
class VoicePlayerReplyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Volatile
    private var may = true

    // The headset goes while the voice makes the sound of [text].
    private fun player(unplugsAt: String? = null) = VoicePlayer(
        context,
        object : Synthesizer {
            override val sampleRate = 16_000

            override fun synthesize(text: String): FloatArray {
                if (text == unplugsAt) may = false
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

    @Test
    fun anAnswerWithoutARuleStillPlays() {
        val player = player(unplugsAt = "Done.")

        spoke(player, "Done.") { true }

        assertEquals(listOf("Done."), player.recent().map { it.text })
    }
}
