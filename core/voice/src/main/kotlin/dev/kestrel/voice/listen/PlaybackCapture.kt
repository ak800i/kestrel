package dev.kestrel.voice.listen

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import dev.kestrel.voice.SAMPLE_RATE

/**
 * Takes the sound that other apps play, through Android's playback capture (design spec, section 8.11): the media, game and
 * unnamed sounds of the apps that allow it, which are the only ones that Android gives. Calls, and Kestrel's own voice, which
 * plays as the assistant's, are none of them. The apps go on playing where and as loud as before.
 */
object PlaybackCapture {
    /** Starts it with the owner's consent [projection]. Throws [IllegalStateException] or [SecurityException] when Android refuses it. */
    // Kestrel asks for the microphone, whose permission this needs too, before it listens at all.
    @SuppressLint("MissingPermission")
    fun open(projection: MediaProjection): PlayedSound {
        val sounds = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val recorder = try {
            AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(BUFFER_BYTES).setAudioPlaybackCaptureConfig(sounds).build()
        } catch (e: UnsupportedOperationException) {
            throw IllegalStateException("Android gives no sound of other apps", e)
        }
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "The capture of the phone's sound could not be opened" }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "The capture of the phone's sound did not start" }
        } catch (e: RuntimeException) {
            recorder.release()
            throw e
        }
        return PlayedSound(
            read = { samples, offset, count -> recorder.read(samples, offset, count, AudioRecord.READ_NON_BLOCKING) },
            release = recorder::release,
        )
    }

    // 200 ms of 16-bit samples, as the microphone's.
    private const val BUFFER_BYTES = SAMPLE_RATE / 5 * 2
}
