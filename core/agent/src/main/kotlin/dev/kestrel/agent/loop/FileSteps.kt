package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FilePort
import dev.kestrel.agent.tools.ActionMapper
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.safety.Proposal

/**
 * The file tools (D56). The owner can take All-files access back during a round, so each call asks for it anew. A call is
 * read against the files as they are now, before the safety check decides it.
 */
internal class FileSteps(private val run: TaskRun) {
    private val files: FilePort get() = run.ports.data.files

    private sealed interface Prepared {
        /** The call cannot run. */
        class Stop(val done: Done) : Prepared

        /** What the safety check decides, and what runs once it let it. */
        class Step(val proposal: Proposal, val act: suspend () -> Done) : Prepared
    }

    suspend fun run(call: AgentCall.OnFiles): Done {
        while (true) {
            if (run.gate()) return run.paused(call.tool)
            if (!files.allowed()) return failed(call, FilePort.OFF)
            val before = run.fresh()
            val step = when (val prepared = prepare(call)) {
                is Prepared.Stop -> return prepared.done
                is Prepared.Step -> prepared
            }
            return when (val clearance = run.decide(step.proposal, before, call.tool, null)) {
                Clearance.Again -> continue
                is Clearance.Stop -> clearance.done
                is Clearance.Go -> step.act()
            }
        }
    }

    private fun prepare(call: AgentCall.OnFiles): Prepared = when (call) {
        is AgentCall.ListFiles -> Prepared.Step(proposal(call)) { result(call, files.list(call.folder, call.name, call.type, call.sort, call.page)) }
        else -> Prepared.Stop(failed(call, "Kestrel cannot do this yet"))
    }

    private fun proposal(call: AgentCall.OnFiles): Proposal = ActionMapper.proposal(call, run.observation.table, run.observation.appLabel)

    private fun result(call: AgentCall.OnFiles, result: DataResult): Done = when (result) {
        is DataResult.Ok -> Done(
            call.tool, if (result.lines.isEmpty()) Outcome.DataEmpty else Outcome.DataOk(result.lines.size), detail = detail(call),
            data = DataResultText.of(result, run.redactor, run.quoting),
        )
        is DataResult.Failed -> failed(call, result.reason)
        else -> failed(call, "this is no result of a file tool")
    }

    private fun failed(call: AgentCall.OnFiles, reason: String) = Done(call.tool, Outcome.Failed(reason), detail = detail(call))

    /** The short argument text of a step, which its result line and summary name (D6); already redacted. */
    private fun detail(call: AgentCall.OnFiles): String? = when (call) {
        is AgentCall.ListFiles -> listOfNotNull(
            call.folder?.let { run.redactor.redact(it) }, call.name?.let { "named ${run.redactor.redact(it)}" }, call.type?.wire, "page ${call.page}".takeIf { call.page != 1 },
        ).joinToString(", ").ifEmpty { null }
        is AgentCall.ReadFile -> listOfNotNull(call.file, "page ${call.page}".takeIf { call.page != 1 }).joinToString(", ")
        is AgentCall.OpenFile -> call.file
        is AgentCall.MoveFile -> call.file
        is AgentCall.DeleteFile -> call.file
        is AgentCall.InstallApk -> call.file
    }

    override fun toString(): String = "FileSteps"
}
