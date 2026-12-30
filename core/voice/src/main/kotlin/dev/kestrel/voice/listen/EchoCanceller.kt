package dev.kestrel.voice.listen

/**
 * Takes the sound that the phone plays out of what its microphone hears (design spec, section 8.11), one frame of 20 ms after
 * the other. After [close] it leaves the frames as they are. Any thread may call it.
 */
internal interface EchoCanceller : AutoCloseable {
    /** How much quieter the last seconds of the recording became, in decibels. */
    val reduction: Float

    /** Removes [played] from [heard], in place. */
    fun process(played: FloatArray, heard: FloatArray)
}

/**
 * [EchoCanceller] with SpeexDSP's adaptive filter and Kestrel's own aligner in front of it, in `libkestrel_echo.so`
 * (`kestrel_echo.h`). The library loads with the first canceller, so that nothing of it is in memory while the owner does not
 * use the filter. Throws [UnsatisfiedLinkError] when it cannot load, and [IllegalStateException] without memory.
 */
internal class SpeexEchoCanceller : EchoCanceller {
    private var echo: Long

    init {
        System.loadLibrary(LIBRARY)
        echo = nativeCreate()
        check(echo != 0L) { "The echo canceller could not be created" }
    }

    override val reduction: Float
        get() = synchronized(this) { if (echo == 0L) 0f else nativeState(echo)[REDUCTION] }

    /** How much later the played sound comes in the recording, in milliseconds, or null until the aligner has found it. */
    val delayMillis: Float?
        get() = synchronized(this) { if (echo == 0L) null else nativeState(echo).let { it[DELAY].takeIf { _ -> it[ALIGNED] != 0f } } }

    override fun process(played: FloatArray, heard: FloatArray) = synchronized(this) {
        require(played.size == RecordFrames.FRAME && heard.size == RecordFrames.FRAME) { "A frame has ${RecordFrames.FRAME} samples" }
        if (echo != 0L) nativeProcess(echo, played, heard)
    }

    override fun close() = synchronized(this) {
        if (echo != 0L) nativeDestroy(echo)
        echo = 0L
    }

    private companion object {
        const val LIBRARY = "kestrel_echo"

        // The places in nativeState's answer.
        const val ALIGNED = 0
        const val DELAY = 1
        const val REDUCTION = 3

        @JvmStatic
        external fun nativeCreate(): Long

        @JvmStatic
        external fun nativeProcess(echo: Long, played: FloatArray, heard: FloatArray)

        @JvmStatic
        external fun nativeState(echo: Long): FloatArray

        @JvmStatic
        external fun nativeDestroy(echo: Long)
    }
}
