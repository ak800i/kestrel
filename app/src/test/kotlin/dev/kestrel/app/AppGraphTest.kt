package dev.kestrel.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The parts of the real graph that need each other come up, whichever one is asked for first. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class AppGraphTest {
    private fun graph() = AppGraph(ApplicationProvider.getApplicationContext<Context>())

    // Listening's microphones need the ways to hear the owner over the phone's sound, which need Listening's options and
    // whether it is on (design spec, section 8.11).
    @Test
    fun listeningAndTheWaysOverThePhonesSoundComeUpInEitherOrder() {
        val listeningFirst = graph()
        val listening = listeningFirst.listening
        assertEquals(false, listeningFirst.overSound.overMedia.now.value.recording)
        assertSame("one Listening for the process", listening, listeningFirst.listening)

        val soundFirst = graph()
        assertEquals(false, soundFirst.overSound.overMedia.now.value.recording)
        assertEquals(false, soundFirst.listening.kestrelOn.value)
    }
}
