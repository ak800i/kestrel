package dev.kestrel.customization.format

/**
 * The one rule of a skill's name (spec 22.3.5 and 22.4.4; B72; plan 8F): 1 to [LIMIT] characters of `a-z`, `0-9` and
 * single hyphens, none at the start or the end. A skill folder's name is one, because it must equal its `SKILL.md`'s
 * `name` and a routine's slug, so that no item can exist that no skill could ever own.
 */
object SkillNames {
    const val LIMIT = 64
    private const val EMPTY = "routine"
    private val NAME = Regex("""^[a-z0-9]+(?:-[a-z0-9]+)*$""")
    private val NOT_NAME = Regex("""[^a-z0-9]+""")

    fun valid(name: String): Boolean = name.length <= LIMIT && NAME.matches(name)

    /**
     * A skill folder's name for a routine called [name] that none of [taken] has (spec 22.6.4): lower case, every other
     * character a hyphen, a run of hyphens one, none at the ends, [EMPTY] when nothing is left; a taken one gets `-2`,
     * `-3`, …, and each is cut to fit [LIMIT] with its suffix. The result is always [valid].
     */
    fun slug(name: String, taken: Set<String>): String {
        val base = name.lowercase().replace(NOT_NAME, "-").trim('-').ifEmpty { EMPTY }
        return generateSequence(1) { it + 1 }
            .map { number -> fitted(base, if (number == 1) "" else "-$number") }
            .first { it !in taken }
    }

    // [base] cut to leave room for [suffix], without a hyphen at its end, then [suffix].
    private fun fitted(base: String, suffix: String): String = base.take(LIMIT - suffix.length).trimEnd('-') + suffix
}
