package dev.kestrel.app.listen

import android.media.AudioAttributes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which audio of another app leaves only the card's button (design D32 item 17 of sub-project 5; section 22.7.2). */
class OtherAudioUsagesTest {
    @Test
    fun mediaAndGameAudioCountAndKestrelsAssistantVoiceAndNotificationsDoNot() {
        assertTrue(OtherAudioUsages.playing(listOf(AudioAttributes.USAGE_ASSISTANT, AudioAttributes.USAGE_MEDIA)))
        assertTrue(OtherAudioUsages.playing(listOf(AudioAttributes.USAGE_GAME)))
        assertFalse(OtherAudioUsages.playing(listOf(AudioAttributes.USAGE_ASSISTANT, AudioAttributes.USAGE_NOTIFICATION)))
        assertFalse(OtherAudioUsages.playing(emptyList()))
    }
}
