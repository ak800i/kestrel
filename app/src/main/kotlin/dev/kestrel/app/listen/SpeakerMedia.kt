package dev.kestrel.app.listen

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

/**
 * Whether the phone's own loudspeaker plays media or game sound of an app (design spec, section 8.11), by the rule of
 * [OtherAudioUsages]. Not while a call rings or lasts, an app's own call too, and not while the sound goes to earbuds, a cable
 * or a Bluetooth speaker.
 */
internal object SpeakerMedia {
    /** Whether an app plays [media], and whether media would come from the [loudspeaker] now. */
    data class Reading(val media: Boolean, val loudspeaker: Boolean)

    /** How long the sound counts as playing after it ended, so that the pause between two songs changes nothing. */
    const val LINGER_MILLIS = 3_000L

    private val SPEAKERS = setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE)

    /** The rule: the [usages] that play now, Android's audio [mode], and the types of the [outputs] that media plays on. */
    fun read(usages: List<Int>, mode: Int, outputs: List<Int>) =
        Reading(OtherAudioUsages.playing(usages), mode == AudioManager.MODE_NORMAL && outputs.any { it in SPEAKERS })

    /** Whether the loudspeaker plays, by these readings. A call or a headset ends it at once. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun Flow<Reading>.playing(): Flow<Boolean> = distinctUntilChanged().transformLatest { now ->
        if (now.loudspeaker && !now.media) delay(LINGER_MILLIS)
        emit(now.loudspeaker && now.media)
    }.distinctUntilChanged()

    /** Follows it while collected, through Android's reports on the main thread, and starts with how it is now. */
    fun follow(context: Context): Flow<Boolean> = callbackFlow<Reading> {
        val audio = context.getSystemService(AudioManager::class.java)
        val main = Handler(Looper.getMainLooper())
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val report = {
            val usages = audio.activePlaybackConfigurations.map { it.audioAttributes.usage }
            trySend(read(usages, audio.mode, audio.getAudioDevicesForAttributes(media).map { it.type }))
            Unit
        }
        val playback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) = report()
        }
        val devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = report()

            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = report()
        }
        val mode = AudioManager.OnModeChangedListener { report() }
        audio.registerAudioPlaybackCallback(playback, main)
        audio.registerAudioDeviceCallback(devices, main)
        audio.addOnModeChangedListener(context.mainExecutor, mode)
        main.post(report)
        awaitClose {
            audio.unregisterAudioPlaybackCallback(playback)
            audio.unregisterAudioDeviceCallback(devices)
            audio.removeOnModeChangedListener(mode)
        }
    }.playing()
}
