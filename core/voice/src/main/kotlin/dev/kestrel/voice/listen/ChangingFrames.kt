package dev.kestrel.voice.listen

import java.util.concurrent.Executor

/** One open recording of the microphone: its frames, and [close], which stops and releases it. */
internal interface Recording {
    val way: MicrophoneWay
    val frames: FrameSource

    fun close()
}

/**
 * The frames of a recording whose way of recording changes while it runs (design spec, section 8.11), as [wanted] says. A
 * change loses no word: [open] opens the second recording in [background], the [first] one goes on meanwhile, and it ends only
 * once the second one has a whole frame. [changed] says that a recording has taken over.
 *
 * Another way than the usual one never costs the listening: when its recording does not open or fails, or when [refuse] says
 * that Android silences it, the usual one records until [wanted] has changed, and [refused] hears of it. When the usual one does
 * not open, the other goes on, and the usual one is tried again a second later. Only when no recording is left is it the
 * microphone's failure.
 *
 * [next] and [nanosToNextFrame] run on the microphone's thread; any thread may call [refuse] and [close].
 */
internal class ChangingFrames(
    first: Recording,
    private val open: (MicrophoneWay) -> Recording,
    private val wanted: () -> MicrophoneWay,
    private val background: Executor,
    private val changed: (Recording) -> Unit,
    private val refused: (MicrophoneWay, Exception?) -> Unit,
    private val clock: () -> Long = System::nanoTime,
) : FrameSource {
    private val lock = Any()

    // Guarded by [lock]: the recording that gives the frames, the one that takes over, and whether one is being opened.
    private var current = first
    private var next: Recording? = null
    private var opening: MicrophoneWay? = null
    private var closed = false
    private var usualFailedAt: Long? = null

    // The way that did not work, until something else is wanted.
    @Volatile
    private var failed: MicrophoneWay? = null

    override fun next(): FloatArray? {
        val asked = wanted()
        if (failed != null && asked != failed) failed = null
        val way = if (asked == failed) MicrophoneWay.USUAL else asked
        val second = follow(way)
        if (second != null) {
            val frame = try {
                second.frames.next()
            } catch (e: IllegalStateException) {
                drop(second)
                fail(second.way, e)
                null
            }
            if (frame != null) {
                takeOver(second)
                return frame
            }
        }
        val recording = synchronized(lock) { current }
        return try {
            recording.frames.next()
        } catch (e: IllegalStateException) {
            // The other recording may have taken the microphone from this one, and then it is about to give its frames.
            if (synchronized(lock) { opening != null || next != null }) return null
            if (recording.way == MicrophoneWay.USUAL || synchronized(lock) { usualFailedAt } != null) throw e
            fail(recording.way, e)
            null
        }
    }

    override fun nanosToNextFrame(): Long = synchronized(lock) { next ?: current }.frames.nanosToNextFrame()

    /** Android gives the recording in [way] only silence. */
    fun refuse(way: MicrophoneWay) {
        if (way != MicrophoneWay.USUAL && failed != way) fail(way, null)
    }

    /** Closes every recording, also one that is still being opened, as soon as it is. */
    fun close() {
        val open = synchronized(lock) {
            closed = true
            listOfNotNull(current, next).also { next = null }
        }
        closeAll(open)
    }

    private fun fail(way: MicrophoneWay, error: Exception?) {
        failed = way
        refused(way, error)
    }

    // Opens the recording of [way] when it is not there, and returns the one that is about to take over.
    private fun follow(way: MicrophoneWay): Recording? {
        val (second, unwanted) = synchronized(lock) {
            val second = next
            when {
                opening != null || closed || usualFailedAt?.let { clock() - it < RETRY_NANOS } == true -> null to null
                second != null -> if (second.way == way) second to null else null.also { next = null } to second
                current.way == way -> null to null
                else -> {
                    opening = way
                    background.execute { openSecond(way) }
                    null to null
                }
            }
        }
        unwanted?.let { background.execute(it::close) }
        return second
    }

    private fun openSecond(way: MicrophoneWay) {
        val recording = try {
            open(way)
        } catch (e: Exception) {
            synchronized(lock) {
                opening = null
                if (way == MicrophoneWay.USUAL) usualFailedAt = clock()
            }
            if (way != MicrophoneWay.USUAL) fail(way, e)
            return
        }
        val late = synchronized(lock) {
            opening = null
            usualFailedAt = null
            if (!closed) next = recording
            closed
        }
        if (late) recording.close()
    }

    private fun takeOver(second: Recording) {
        val before = synchronized(lock) {
            if (closed) return
            current.also {
                current = second
                next = null
            }
        }
        changed(second)
        background.execute(before::close)
    }

    private fun drop(second: Recording) {
        synchronized(lock) { if (next === second) next = null }
        background.execute(second::close)
    }

    private fun closeAll(recordings: List<Recording>) {
        val errors = recordings.mapNotNull { runCatching(it::close).exceptionOrNull() }
        val first = errors.firstOrNull() ?: return
        errors.drop(1).forEach(first::addSuppressed)
        throw first
    }

    private companion object {
        const val RETRY_NANOS = 1_000_000_000L
    }
}
