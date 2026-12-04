package dev.kestrel.customization.format

import dev.kestrel.agent.guidance.SkillName

/**
 * The names that Kestrel gives skill folders (spec 22.6.4; plan 8F), by the one rule of a skill's name, [SkillName]: a
 * skill folder's name is one, because it must equal its `SKILL.md`'s `name` and a routine's slug, so that no item can
 * exist that no skill could ever own.
 */
object SkillNames {
    private const val EMPTY = "routine"
    private val NOT_NAME = Regex("""[^a-z0-9]+""")

    /**
     * A skill folder's name for a routine called [name] that none of [taken] has (spec 22.6.4): lower case, every other
     * character a hyphen, a run of hyphens one, none at the ends, [EMPTY] when nothing is left; a taken one gets `-2`,
     * `-3`, …, and each is cut to fit [SkillName.LIMIT] with its suffix. The result is always [SkillName.valid].
     */
    fun slug(name: String, taken: Set<String>): String {
        val base = name.lowercase().replace(NOT_NAME, "-").trim('-').ifEmpty { EMPTY }
        return generateSequence(1) { it + 1 }
            .map { number -> fitted(base, if (number == 1) "" else "-$number") }
            .first { it !in taken }
    }

    // [base] cut to leave room for [suffix], without a hyphen at its end, then [suffix].
    private fun fitted(base: String, suffix: String): String = base.take(SkillName.LIMIT - suffix.length).trimEnd('-') + suffix
}
