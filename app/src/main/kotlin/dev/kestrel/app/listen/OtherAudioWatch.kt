package dev.kestrel.app.listen

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper

/**
 * Which audio counts as another app's media or game audio (design D32 item 17 of sub-project 5; design spec, section
 * 22.7.2): the one rule of the voice channel's confirmations and of the "Ask Kestrel?" offer. Kestrel's own voice uses the
 * assistant usage.
 */
internal object OtherAudioUsages {
    private val USAGES = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME)

    /** Whether one of the [usages] that play now is media or game audio. */
    fun playing(usages: List<Int>): Boolean = usages.any { it in USAGES }
}

/**
 * Follows whether another app plays media or game audio while Kestrel is on (section 22.7.2), through Android's playback
 * callback on the main thread, and reports each change through [changed], and the state once at the start of each watch.
 * The Orchestrator learns it as `Event.OtherAudio`, so that the rules read it without a binder call.
 */
internal class OtherAudioWatch(private val audio: AudioManager, private val changed: (Boolean) -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    // Only the main thread uses these.
    private var watching = false
    private var last: Boolean? = null

    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) = report(configs)
    }

    /** Watches while [on], and stops otherwise. Any thread may call it. */
    fun watch(on: Boolean) {
        main.post {
            if (on == watching) return@post
            watching = on
            if (on) {
                audio.registerAudioPlaybackCallback(callback, main)
                report(audio.activePlaybackConfigurations)
            } else {
                audio.unregisterAudioPlaybackCallback(callback)
                last = null
            }
        }
    }

    private fun report(configs: List<AudioPlaybackConfiguration>) {
        val now = OtherAudioUsages.playing(configs.map { it.audioAttributes.usage })
        if (now == last) return
        last = now
        changed(now)
    }

    override fun toString(): String = "OtherAudioWatch(watching=$watching)"
}
