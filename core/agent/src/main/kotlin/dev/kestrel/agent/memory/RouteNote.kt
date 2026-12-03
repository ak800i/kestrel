package dev.kestrel.agent.memory

import kotlinx.serialization.Serializable

/** One step of a route note's path: a fixed verb and, except for `back`, the label of the element it acts on. */
data class RouteStep(val verb: String, val label: String?) {
    override fun toString(): String = "RouteStep(verb=$verb, labelLength=${label?.length})"
}

/**
 * A route note (design D22; r61): a short path of fixed verbs and quoted labels, such as
 * `open "Chats" → tap "New chat" → tap "Search"`, kept per app [packageName] with the app's [version] and the phone's
 * [language] as data. A note goes into prompts only once two verified tasks proposed the same path ([active]), and two
 * [strikes] remove it. 1.1.0's stored route note, which plan 8E's Tasks 6, 7 and 13 replace with route lines; its path's
 * grammar is [RoutePath]. Its labels are screen content, so toString prints only counts (D32 item 42).
 */
@Serializable
data class RouteNote(
    val packageName: String,
    val path: String,
    val version: String? = null,
    val language: String? = null,
    val proposals: Int = 1,
    val strikes: Int = 0,
    val created: Long = 0,
) {
    val active: Boolean get() = proposals >= 2

    override fun toString(): String =
        "RouteNote(packageLength=${packageName.length}, pathLength=${path.length}, proposals=$proposals, strikes=$strikes)"
}
