package dev.kestrel.app.debug

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.port.DataPort
import dev.kestrel.app.agent.TaskEvidence
import dev.kestrel.app.agent.TaskWitness
import dev.kestrel.app.customization.RoundCustomizations
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.safety.Category

/**
 * The debug build's witness of one round of a goal (plan 6B-basefix): it keeps the newest [MAX_SAID] texts that Kestrel
 * said with `say` and as many of its questions, for agent-task's marker and digits, and, when the round's options carry a run's [marker] (`voice -Send
 * heard --es marker`), it watches the round's data tools for it ([MarkerWatch]). A round in an evaluation session keeps
 * its safety mode (plan 8C), and every round the customization context that its pin names, for agent-task's `context=`
 * (plan 8I, change 7). VoiceHooks installs [open] as AppGoalEnvironment.witnesses beside Listening.inputs. The
 * texts stay in memory, with the newest rounds' evidence that AppGoalEnvironment keeps.
 */
internal class DebugTaskWitness(
    private val marker: String?,
    private val inSession: Boolean = false,
    private var afterSendApproval: (() -> Unit)? = null,
) : TaskWitness {
    private val texts = ArrayDeque<String>()
    private val questions = ArrayDeque<String>()

    @Volatile
    private var mode: String? = null

    @Volatile
    private var watched: MarkerWatch? = null

    @Volatile
    private var context: CustomizationContext? = null

    override fun said(text: String) = keep(texts, text)

    override fun asked(question: String) = keep(questions, question)

    override fun approved(category: Category) {
        if (category != Category.SENDING || !inSession) return
        val deliver = afterSendApproval ?: return
        afterSendApproval = null
        deliver()
    }

    private fun keep(kept: ArrayDeque<String>, text: String) = synchronized(kept) {
        kept.addLast(text)
        if (kept.size > MAX_SAID) kept.removeFirst()
    }

    override fun watch(data: DataPort): DataPort = marker?.let { MarkerWatch(data, it).also { watch -> watched = watch } } ?: data

    // Plan 8C: a round in an evaluation session keeps the safety mode that it runs in, for agent-task's mode=.
    override fun settings(settings: AgentSettings) {
        if (inSession) mode = RoundOverrides.word(settings.safety.mode)
    }

    // Plan 8I, change 7: the context of the round's pin, the one record of it that every later load of the command reads.
    override fun pinned(pin: GuidancePin) {
        context = pin.context
    }

    override val evidence: TaskEvidence
        get() = TaskEvidence(synchronized(texts) { texts.toList() }, marker?.let { watched?.seen ?: false }, mode, context, synchronized(questions) { questions.toList() })

    override fun toString(): String = "DebugTaskWitness(marker=${marker != null})"

    companion object {
        /** How many of a task's newest `say` texts, and of its questions, the witness keeps. */
        const val MAX_SAID = 32

        /** The task option that carries a run's marker (VoiceHooks.taskOptions). */
        const val MARKER = "marker"
        const val AFTER_SEND_APPROVAL = "afterSendApproval"

        /** The witness of a task with [options]. */
        fun open(options: Map<String, String>, correct: (String) -> Unit = {}): TaskWitness =
            DebugTaskWitness(
                options[MARKER]?.takeIf { it.isNotBlank() },
                inSession = RoundCustomizations.OPTION in options,
                afterSendApproval = options[AFTER_SEND_APPROVAL]?.let { words -> { correct(words) } },
            )
    }
}
