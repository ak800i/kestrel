package dev.kestrel.agent.memory

/**
 * A skill that one call of the versatile model drafted from a verified task after the owner's yes to its offer (spec 22.8.1
 * and 22.6.4; plan 8H, "Changes to the design" 15): a short [name] for the owner, a one-paragraph [description] of what it
 * does and when to use it, its [instructions] in plain words, its checked [routine], and the [signature] of the task's kind
 * that the offer was made for. Kestrel's code builds the skill's files from it, never from the model's bytes. toString
 * prints only lengths and counts.
 */
class SkillDraft(val name: String, val description: String, val instructions: String, val routine: Routine, val signature: String) {
    override fun toString(): String =
        "SkillDraft(name=${name.length}, description=${description.length}, instructions=${instructions.length}, routine=$routine)"

    companion object {
        const val NAME_LIMIT = 64
        const val DESCRIPTION_LIMIT = 1_024
        const val INSTRUCTIONS_LIMIT = 4_000

        /** The draft's request's `RequestMeta.taskId` for offer [offer]. */
        fun taskId(offer: String): String = TASK_PREFIX + offer

        /** Whether [taskId] is a draft's, for the pages of the logs. */
        fun isDraft(taskId: String): Boolean = taskId.startsWith(TASK_PREFIX)

        private const val TASK_PREFIX = "skill-draft-"
    }
}
