package dev.kestrel.conversation.goal

import dev.kestrel.agent.guidance.SkillName

/**
 * A skill that the owner starts with its `/` on the conversation screen (spec 22.6.3; plan 8F): [name], the skill's, and
 * [task], the typed words after it, without the whitespace around them. Only a typed command starts one; by voice there
 * is no slash. toString prints only lengths.
 */
data class SkillStart(val name: String, val task: String) {
    override fun toString(): String = "SkillStart(name=${name.length} chars, task=${task.length} chars)"

    companion object {
        // `/` at the first character, the name up to the end or the first whitespace, then the task.
        private val START = Regex("""^/(\S+)(?:\s+([\s\S]*))?$""")

        /** The text that starts the skill [name] in the conversation field, ready for the task: `/name ` (spec 22.6.3). */
        fun typed(name: String): String {
            require(SkillName.valid(name)) { "No skill's name" }
            return "/$name "
        }

        /**
         * The start that [text] makes: `/` at its first character, a skill's name ([SkillName]), then the end or whitespace
         * and the task; null for anything else, which is ordinary text.
         */
        fun parse(text: String): SkillStart? {
            val match = START.matchEntire(text) ?: return null
            val name = match.groupValues[1]
            return if (SkillName.valid(name)) SkillStart(name, match.groupValues[2].trim()) else null
        }
    }
}
