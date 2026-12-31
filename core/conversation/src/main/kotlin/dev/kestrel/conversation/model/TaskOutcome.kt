package dev.kestrel.conversation.model

import dev.kestrel.agent.EndReason

/** How a task ended, in the few words that the owner needs (spec 10.1 and 22.2.1): an unverified result is never "Done". */
enum class TaskOutcome {
    DONE,
    NOT_VERIFIED,
    STOPPED,
    COULD_NOT,
    ;

    companion object {
        fun of(end: EndReason): TaskOutcome = when (end) {
            EndReason.FINISHED -> DONE
            EndReason.UNVERIFIED -> NOT_VERIFIED
            EndReason.CANCELLED, EndReason.DECLINED, EndReason.HAND_OVER_EXPIRED, EndReason.STOPPED_AT_LIMIT, EndReason.PAUSED_AT_LIMIT,
            EndReason.INTERRUPTED, EndReason.PAUSED_TOO_LONG,
            -> STOPPED
            EndReason.FAILED_BY_MODEL, EndReason.STUCK, EndReason.NOT_RESPONDING, EndReason.INVALID_CALLS, EndReason.PROVIDER, EndReason.NO_PROFILE, EndReason.NO_SCREEN,
            EndReason.AGENT_FREE, EndReason.TEST_MODE, EndReason.CONTEXT_TOO_SMALL, EndReason.MODEL_UNUSABLE, EndReason.KESTREL_ERROR,
            -> COULD_NOT
        }
    }
}
