package dev.kestrel.agent.port

import dev.kestrel.agent.replay.RequestRecord
import dev.kestrel.providers.chat.ChatResponse

/**
 * Where a debug build keeps each request that a run sends to its models, with the model's [ChatResponse] (null after a
 * provider's error or a timeout), so that a replay sends it again with the code of its own time and compares the choice
 * (plan 9B's fast loop), and the measurements of each reading of a list's formatting ([traced]), so that a misread mark
 * can be explained after the run without any capture being kept. A release build's runs record nothing ([NONE]).
 */
fun interface RequestRecorder {
    suspend fun recorded(record: RequestRecord, response: ChatResponse?)

    suspend fun traced(trace: FormattingTrace) {}

    companion object {
        val NONE = RequestRecorder { _, _ -> }
    }
}
