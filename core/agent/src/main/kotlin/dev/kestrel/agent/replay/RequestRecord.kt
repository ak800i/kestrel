package dev.kestrel.agent.replay

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.loop.AuditEvidence
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.TaskSafety
import dev.kestrel.screen.model.ScreenSnapshot

/**
 * One request that a run sent to [role]'s model [model] at its step [step], as it sent it ([request]), with what a replay
 * needs to build it again with the code of its own time ([RequestReplay.rebuild]) and to judge the model's choice there.
 */
sealed interface RequestRecord {
    val step: Int
    val role: ModelRole
    val model: String
    val request: ChatRequest

    /**
     * A step's request: [settings] are the run's effective settings, from which its fixed part is built
     * ([dev.kestrel.agent.loop.StepFrame]), and [judge] is what the safety check reads to judge the step's call.
     */
    class Step(
        override val step: Int,
        override val role: ModelRole,
        override val model: String,
        override val request: ChatRequest,
        val settings: AgentSettings,
        val judge: JudgeInputs,
    ) : RequestRecord {
        override fun toString(): String = "RequestRecord.Step(step=$step, role=$role, request=$request)"
    }

    /** The completion audit's request, which its [evidence] builds ([dev.kestrel.agent.loop.CompletionAudits.request]). */
    class Audit(
        override val step: Int,
        override val role: ModelRole,
        override val model: String,
        override val request: ChatRequest,
        val evidence: AuditEvidence,
    ) : RequestRecord {
        override fun toString(): String = "RequestRecord.Audit(step=$step, role=$role, evidence=$evidence)"
    }

    /** A vision parse's request, whose screenshot is never recorded, so that no replay can send it again. */
    class Parse(override val step: Int, override val role: ModelRole, override val model: String, override val request: ChatRequest) : RequestRecord {
        override fun toString(): String = "RequestRecord.Parse(step=$step, role=$role)"
    }
}

/**
 * What the safety check read when the step was asked: the [screen] and its [table] as the model saw them, the run's
 * [safety], and the address behind each web number that the run had then ([webAddresses]), which a fetch by number stands for.
 */
class JudgeInputs(val screen: ScreenSnapshot, val table: ObservationTable, val appLabel: String?, val safety: TaskSafety, val webAddresses: Map<String, String>) {
    override fun toString(): String = "JudgeInputs(elements=${screen.elements.size}, table=${table.size}, safety=$safety, webAddresses=${webAddresses.size})"
}
