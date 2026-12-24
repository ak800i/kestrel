package dev.kestrel.testapp

/**
 * The state of the real-touch screen ([TouchPromptActivity]), which a script that needs the owner's real finger drives
 * through [TouchPromptReceiver] (plan 9C, the owner's rules for a real touch): the phone itself says when to touch, counts
 * down, and says afterwards whether a touch came. The screen is the task's own screen, so that the finger lands where
 * Kestrel's touch detection works, and nothing of this app stands between them.
 *
 * Before [arm] the screen says to wait; [arm] shows TOUCH NOW with the countdown for at least [MIN_SECONDS]; [finish]
 * shows the result that the script found. Every touch of the screen is counted by when it came: [early] before the
 * prompt, [inWindow] while it showed, [late] after its countdown ran out. [clock] gives milliseconds.
 */
class TouchPrompt(private val clock: () -> Long) {
    enum class Target(val wire: String, val words: String) {
        SCREEN("screen", "Touch the middle of the screen once."),
        BUTTON("button", "Tap the button TAP HERE once."),
        ;

        companion object {
            fun of(wire: String?): Target? = entries.firstOrNull { it.wire == wire }
        }
    }

    enum class Outcome(val wire: String, val words: String) {
        ACTED("acted", "Touch registered. Kestrel stopped its task."),
        NOT_ACTED("not-acted", "Touch registered, but Kestrel did not stop its task."),
        NONE("no-touch", "No touch was detected."),
        ;

        companion object {
            fun of(wire: String?): Outcome? = entries.firstOrNull { it.wire == wire }
        }
    }

    sealed interface Phase {
        val wire: String

        data object Waiting : Phase {
            override val wire = "waiting"
        }

        data class Armed(val target: Target, val until: Long) : Phase {
            override val wire = "armed"
        }

        data class Finished(val outcome: Outcome) : Phase {
            override val wire = "finished"
        }
    }

    var phase: Phase = Phase.Waiting
        private set
    var early = 0
        private set
    var inWindow = 0
        private set
    var late = 0
        private set

    /**
     * Shows TOUCH NOW for [target] for [seconds]. It keeps the count of touches before the prompt, since [reset], so that
     * a touch that came too early shows in the answer.
     */
    fun arm(target: Target, seconds: Int) {
        require(seconds >= MIN_SECONDS) { "A real touch gets at least $MIN_SECONDS seconds, not $seconds." }
        inWindow = 0
        late = 0
        phase = Phase.Armed(target, clock() + seconds * 1000L)
    }

    /** Counts a touch of the screen that started now. */
    fun touched() {
        when (val now = phase) {
            Phase.Waiting -> early++
            is Phase.Armed -> if (clock() <= now.until) inWindow++ else late++
            is Phase.Finished -> late++
        }
    }

    /** Shows the script's result of the window. */
    fun finish(outcome: Outcome) {
        phase = Phase.Finished(outcome)
    }

    /** Back to "wait", for the next window. */
    fun reset() {
        phase = Phase.Waiting
        early = 0
        inWindow = 0
        late = 0
    }

    /** The whole seconds left of the countdown, 0 once it ran out, or null outside a window. */
    fun secondsLeft(): Int? = (phase as? Phase.Armed)?.let { ((it.until - clock()).coerceAtLeast(0) + 999) / 1000 }?.toInt()

    /** The screen's large words, and the smaller line under them. */
    fun words(): Pair<String, String> = when (val now = phase) {
        Phase.Waiting -> "WAIT" to "Do not touch the screen yet."
        is Phase.Armed -> if (secondsLeft() == 0) "TIME IS UP" to "Checking whether Kestrel saw a touch." else "TOUCH NOW" to now.target.words
        is Phase.Finished -> (if (now.outcome == Outcome.NONE) "NO TOUCH" else "TOUCH REGISTERED") to now.outcome.words
    }

    /** One line of `name=value` pairs for the script, without any text of the screen. */
    fun answer(): String {
        val target = (phase as? Phase.Armed)?.target?.wire ?: "none"
        val outcome = (phase as? Phase.Finished)?.outcome?.wire ?: "none"
        return "phase=${phase.wire} target=$target left=${secondsLeft() ?: "none"} outcome=$outcome early=$early touches=$inWindow late=$late"
    }

    /** [answer], then the screen's two lines of [words], each after a semicolon, which none of them holds. */
    fun reply(): String = words().let { (big, small) -> "${answer()};$big;$small" }

    companion object {
        /** The shortest window that a real touch gets (the owner's rule of 2026-12-19). */
        const val MIN_SECONDS = 20
    }
}
