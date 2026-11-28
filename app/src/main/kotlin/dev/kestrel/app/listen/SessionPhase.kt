package dev.kestrel.app.listen

/**
 * Where Kestrel's voice session is in its life (design spec, section 8.5), which [Listening] keeps and the hook
 * voice-state answers as `session=`, in lower case.
 */
internal enum class SessionPhase {
    /** No voice session: none has opened yet, or the last one's close has returned. */
    CLOSED,

    /**
     * The session listens: its speech detector and its keyword spotter have loaded, and its recogniser or its voice still
     * load.
     */
    LOADING,

    /** The session's engines have all loaded, the recogniser and the voice too: Kestrel can speak and hear an answer. */
    READY,

    /**
     * The session closes: from the moment that Kestrel stops using it until its close has returned, which can take
     * seconds, because a native load cannot stop half-way.
     */
    CLOSING,
    ;

    /** Whether the session listens: it has opened, and its close has not started. */
    val listens: Boolean get() = this == LOADING || this == READY
}
