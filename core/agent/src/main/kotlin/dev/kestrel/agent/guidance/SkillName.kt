package dev.kestrel.agent.guidance

/**
 * The one rule of a skill's name (spec 22.3.5, 22.4.4 and 22.6.3; B72; plan 8F): 1 to [LIMIT] characters of `a-z`, `0-9`
 * and single hyphens, none at the start or the end. The store's layout files a skill folder by it, and a typed `/name`
 * starts a skill by it, so both read the same names.
 */
object SkillName {
    const val LIMIT = 64
    private val NAME = Regex("""^[a-z0-9]+(?:-[a-z0-9]+)*$""")

    fun valid(name: String): Boolean = name.length <= LIMIT && NAME.matches(name)
}
