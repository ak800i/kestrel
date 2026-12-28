package dev.kestrel.agent.loop

import dev.kestrel.agent.port.FilePort
import dev.kestrel.agent.tools.AgentCall

/** The file tools (D56). The owner can take All-files access back during a round, so each call asks for it anew. */
internal class FileSteps(private val run: TaskRun) {
    private val files: FilePort get() = run.ports.data.files

    suspend fun run(call: AgentCall.OnFiles): Done {
        if (!files.allowed()) return Done(call.tool, Outcome.Failed(FilePort.OFF))
        return Done(call.tool, Outcome.Failed("Kestrel cannot do this yet"))
    }

    override fun toString(): String = "FileSteps"
}
