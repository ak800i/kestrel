package dev.kestrel.voice.listen

/** How the phone's microphone records (design spec, sections 8.1 and 8.11). */
enum class MicrophoneWay {
    /** As for speech recognition, `VOICE_RECOGNITION`, which leaves the sound as it is. */
    USUAL,

    /** As in a call, `VOICE_COMMUNICATION`, from which the phone itself takes out what its loudspeaker plays. */
    CALL,
}

/**
 * How a [MicCapture] hears the owner over what the phone plays (design spec, section 8.11). One implementation decides for
 * every microphone of Kestrel's, the voice session's and the lesson's. Its functions are called on the microphone's thread
 * and on the threads that start and stop it, and must return at once.
 */
interface OverMedia {
    /** The way that a running recording should record now. The recording reads it before each frame and follows it. */
    val wanted: MicrophoneWay

    /** The phone's own sound, which the recording takes out of what it hears, or null. The recording reads it before each frame. */
    val played: PlayedSound? get() = null

    /** A recording started, which records in the usual way first. */
    fun started()

    /** The running recording records in [way] from now on. */
    fun records(way: MicrophoneWay)

    /**
     * The running recording could not record in [way], because it did not open, failed, or was silenced by Android for
     * another app, so it records in the usual way until [wanted] has changed and come back. [error] is null for the last.
     */
    fun refused(way: MicrophoneWay, error: Exception?)

    /** Taking [played] out made the recording quieter by [reduction] decibels in the last seconds. It comes twice a second. */
    fun filtered(reduction: Float) = Unit

    /** [played] cannot be taken out, and the recording goes on as it is. */
    fun filterFailed(error: Throwable) = Unit

    /** The recording stopped. */
    fun stopped()

    /** Records in the usual way, whatever plays. */
    object None : OverMedia {
        override val wanted = MicrophoneWay.USUAL

        override fun started() = Unit

        override fun records(way: MicrophoneWay) = Unit

        override fun refused(way: MicrophoneWay, error: Exception?) = Unit

        override fun stopped() = Unit
    }
}
