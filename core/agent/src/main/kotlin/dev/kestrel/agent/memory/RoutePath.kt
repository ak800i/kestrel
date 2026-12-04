package dev.kestrel.agent.memory

import dev.kestrel.commands.text.Normalizer

/**
 * A route's path (section 11.9; spec 22.5.7): a short path of fixed verbs and quoted labels, such as
 * `open "Chats" → tap "New chat" → tap "Search"`, at most [MAX_STEPS] steps and [MAX_LENGTH] characters, each label at
 * most [MAX_LABEL] characters. The run's admission and the store's route lines read and write it by this one grammar.
 */
object RoutePath {
    val VERBS = listOf("long press", "type into", "open", "tap", "scroll", "back")
    const val MAX_STEPS = 8
    const val MAX_LABEL = 40
    const val MAX_LENGTH = 200
    private const val ARROW = " → "

    // A label holds no quote and no line break of any kind, so that a route can never start a line of its own in a prompt.
    private val STEP = Regex("""^(long press|type into|open|tap|scroll)\s+"([^"\p{Cntrl}\u0085\u2028\u2029]{1,40})"$|^(back)$""")

    /** The steps of [text], or null when it is not a path of the fixed verbs with quoted labels. */
    fun parse(text: String): List<RouteStep>? {
        if (text.isBlank() || text.length > MAX_LENGTH) return null
        val parts = text.trim().split(Regex("""\s*(?:→|->)\s*"""))
        if (parts.size > MAX_STEPS) return null
        return parts.map { part ->
            val match = STEP.matchEntire(part.trim()) ?: return null
            if (match.groupValues[3].isNotEmpty()) {
                RouteStep("back", null)
            } else {
                RouteStep(match.groupValues[1], match.groupValues[2].trim().ifEmpty { return null })
            }
        }
    }

    /** The one written form of [steps], which two tasks must both propose before the route is suggested. */
    fun format(steps: List<RouteStep>): String =
        steps.joinToString(ARROW) { if (it.label == null) it.verb else "${it.verb} \"${it.label}\"" }

    /**
     * A route's identity (plan 8E): its verbs, and its labels folded by the one rule by which Kestrel compares screen text
     * ([Normalizer], design spec section 9.6). So a row's label as the observation shows it to the model ("Saved Messages ·
     * Bread and milk") and as 1.1.0's route notes stored the row's element label ("Saved Messages Bread and milk") are
     * one route. Every comparison of two routes, or of a written label with a label on the screen, goes through it.
     */
    fun key(steps: List<RouteStep>): String =
        steps.joinToString(ARROW) { if (it.label == null) it.verb else "${it.verb} \"${Normalizer.normalize(it.label)}\"" }

    /** The identity ([key]) of the route that [text] writes; null when it is not a path of the fixed verbs. */
    fun key(text: String): String? = parse(text)?.let(::key)

    /** Whether a label that a route writes names the element whose label the model saw as [seen], by [key]'s folding. */
    fun names(label: String, seen: String): Boolean = Normalizer.normalize(label).let { it.isNotEmpty() && it == Normalizer.normalize(seen) }
}

/** One step of a route note's path: a fixed verb and, except for `back`, the label of the element it acts on. */
data class RouteStep(val verb: String, val label: String?) {
    override fun toString(): String = "RouteStep(verb=$verb, labelLength=${label?.length})"
}
