package dev.kestrel.voice.listen

/**
 * The frames of [microphone] without the sound that the phone plays, while [played] gives that sound (design spec, section
 * 8.11), and as they are otherwise. [canceller] makes the filter for each new sound.
 *
 * The filter needs a sound before its echo, but Android may give Kestrel the sound later than the loudspeaker plays it. So
 * the microphone's frames wait for [HOLD] frames in the filter. A start of the filter holds them back, and its end lets them
 * go at once, unfiltered, so no word is lost and none comes twice. [filtered] hears twice a second by how many decibels the
 * filter lowers the recording. A filter that cannot be made, which [failed] hears, leaves
 * the frames as they are.
 */
internal class FilteredFrames(
    private val microphone: FrameSource,
    private val played: () -> PlayedSound?,
    private val canceller: () -> EchoCanceller = ::SpeexEchoCanceller,
    private val filtered: (Float) -> Unit = {},
    private val failed: (Throwable) -> Unit = {},
) : FrameSource,
    AutoCloseable {
    // Only the microphone's thread uses these, except [filter], which close() closes.
    private var sound: PlayedSound? = null
    private val held = ArrayDeque<FloatArray>()
    private var frames = 0

    @Volatile
    private var filter: EchoCanceller? = null

    override fun next(): FloatArray? {
        val now = played()
        if (now !== sound) follow(now)
        val by = filter ?: return held.removeFirstOrNull() ?: microphone.next()
        val heard = microphone.next() ?: return null
        val plays = checkNotNull(sound).frame()
        held.addLast(heard)
        if (held.size <= HOLD) return null
        return held.removeFirst().also {
            by.process(plays, it)
            if (++frames % REPORT == 0) filtered(by.reduction)
        }
    }

    override fun nanosToNextFrame(): Long = microphone.nanosToNextFrame()

    private fun follow(now: PlayedSound?) {
        filter?.close()
        filter = null
        sound = now
        if (now == null) return
        filter = try {
            canceller()
        } catch (e: LinkageError) {
            failed(e)
            null
        } catch (e: IllegalStateException) {
            failed(e)
            null
        }
    }

    /** Ends the filter after the microphone's last frame. */
    override fun close() {
        filter?.close()
    }

    internal companion object {
        /** 120 ms: PlayedSound's cushion of 60 ms, and as much again for a sound that comes late. */
        const val HOLD = 6
        const val REPORT = 25
    }
}
