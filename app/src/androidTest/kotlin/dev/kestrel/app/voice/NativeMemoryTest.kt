package dev.kestrel.app.voice

import android.os.Build
import android.os.Debug
import dev.kestrel.voice.NativeMemory
import dev.kestrel.voice.models.Engine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kestrel's own native library, and its purge of the allocator after the engines closed (design spec, section 8.5). */
class NativeMemoryTest {
    @Test
    fun thePurgeAfterAClosedRecognizerTakesThePlatformsStrongestOptionAndKeepsNoMoreMemory() {
        VoiceTests.assumeModels(Engine.ASR)
        // The recogniser holds about 700 MB, which its close frees.
        runBlocking { VoiceTests.graph.voice.recognizer() }.close()
        val before = Debug.getPss()

        val purged = NativeMemory.purge()
        val after = Debug.getPss()

        VoiceTests.log("Native memory: PSS $before KB before the purge and $after KB after it ($purged)")
        assertEquals(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) NativeMemory.Purge.ALL else NativeMemory.Purge.PURGE, purged)
        assertTrue("The purge left more memory: $before KB before it, $after KB after it", after <= before + 10_240)
    }
}
