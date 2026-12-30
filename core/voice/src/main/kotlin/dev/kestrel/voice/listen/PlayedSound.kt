package dev.kestrel.voice.listen

/**
 * The sound that the phone plays, as Android gives it to Kestrel (design spec, section 8.11), in frames that keep step with
 * the microphone's. [read] copies at most the asked number of 16-bit samples that have arrived, without blocking, as
 * [RecordFrames] asks for it, and [release] ends the capture. It holds a fraction of a second in memory and nothing else ever
 * gets it: the echo canceller subtracts it, and it is overwritten.
 *
 * Any thread may call it.
 */
class PlayedSound(
    private val read: (samples: ShortArray, offset: Int, count: Int) -> Int,
    private val release: () -> Unit,
) : AutoCloseable {
    private val ring = ShortArray(ROOM)
    private val part = ShortArray(FRAME)

    // Guarded by this object: the samples that wait in the ring from [from] on, and whether enough have come to start.
    private var from = 0
    private var waiting = 0
    private var started = false
    private var closed = false
    private var silentFrames = 0
    private var received = false
    private var failure: IllegalStateException? = null

    /**
     * Whether what plays reaches Kestrel. An app can forbid it, and then Android gives only zeros: so many of them in a row
     * that a pause in the music is no reason.
     */
    val comes: Boolean get() = synchronized(this) { received && silentFrames < SILENT_FRAMES && failure == null && !closed }

    /** Long enough to tell a silent app from a capture that has just started. */
    val silent: Boolean get() = synchronized(this) { silentFrames >= SILENT_FRAMES }

    /** The failure of the capture, after which it gives silence. */
    val error: Exception? get() = synchronized(this) { failure }

    /** The next 20 ms, or silence when they have not come. */
    fun frame(): FloatArray = synchronized(this) {
        if (!closed && failure == null) take()
        // A little always waits, because the sound arrives in larger pieces than the microphone's.
        if (!started && waiting >= FRAME + CUSHION) started = true
        if (waiting < FRAME) started = false
        if (waiting > MOST) skip(waiting - CUSHION - FRAME)
        if (!started) {
            silence()
            return FloatArray(FRAME)
        }
        var sounds = false
        val frame = FloatArray(FRAME) {
            val sample = ring[(from + it) % ROOM]
            if (sample != ZERO) sounds = true
            sample / 32_768f
        }
        skip(FRAME)
        if (sounds) {
            received = true
            silentFrames = 0
        } else {
            silence()
        }
        frame
    }

    private fun silence() {
        if (silentFrames < SILENT_FRAMES) silentFrames++
    }

    private fun skip(count: Int) {
        from = (from + count) % ROOM
        waiting -= count
    }

    private fun take() {
        while (true) {
            val count = read(part, 0, FRAME)
            if (count < 0) failure = IllegalStateException("The capture of the phone's sound failed with error $count")
            if (count <= 0) return
            // The oldest go first when nobody took them.
            if (waiting + count > ROOM) skip(waiting + count - ROOM)
            for (index in 0 until count) ring[(from + waiting + index) % ROOM] = part[index]
            waiting += count
        }
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            ring.fill(0)
            waiting = 0
        }
        release()
    }

    internal companion object {
        private const val FRAME = RecordFrames.FRAME
        private const val ZERO: Short = 0

        /** 60 ms wait, and never more than 200 ms. */
        const val CUSHION = 3 * FRAME
        const val MOST = 10 * FRAME
        private const val ROOM = 20 * FRAME

        /** 5 s of zeros. */
        const val SILENT_FRAMES = 250
    }
}
