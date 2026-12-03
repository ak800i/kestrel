package dev.kestrel.customization.routes

import dev.kestrel.agent.memory.RoutePath

/**
 * The one rule of a route's line (spec 22.5.7; plan 8E): `- <path> (version <version>, <language>)` under the heading
 * "Routes" of `instructions/apps/<package>.instructions.md`, whose `applyTo` names the app. A first route makes the file;
 * a later one goes after the last line under the heading, and the owner's other text stays as it is.
 */
object RouteLines {
    const val HEADING = "## Routes"
    private const val ITEM = "- "
    private val TAIL = Regex("""\s+\((?:version [^,()]+)?(?:, )?(?:[A-Za-z0-9-]+)?\)$""")

    fun path(packageName: String): String = "instructions/apps/$packageName.instructions.md"

    /** A route's line: [path], and its [version] and [language] in parentheses, each left out when it is missing. */
    fun line(path: String, version: String?, language: String?): String {
        val tail = listOfNotNull(version?.let { "version $it" }, language).joinToString(", ")
        return ITEM + path + if (tail.isEmpty()) "" else " ($tail)"
    }

    /** [text] with [line] after the last line under "Routes"; the app's new file for a null [text]. */
    fun withRoute(text: String?, packageName: String, line: String): String {
        if (text == null) return "---\napplyTo: 'app:$packageName'\n---\n$HEADING\n$line\n"
        val end = if ("\r\n" in text) "\r\n" else "\n"
        val lines = text.split("\n").map { it.removeSuffix("\r") }.toMutableList()
        val heading = lines.indexOfFirst { it.trim() == HEADING }
        if (heading < 0) {
            val body = text.trimEnd('\r', '\n')
            return body + end + end + HEADING + end + line + end
        }
        var after = heading
        for (index in heading + 1 until lines.size) {
            val current = lines[index]
            if (current.startsWith("#")) break
            if (current.startsWith(ITEM)) after = index
        }
        lines.add(after + 1, line)
        return lines.joinToString(end)
    }

    /** The paths of the routes under "Routes" in [text], each in its one written form. */
    fun routes(text: String): Set<String> = routeLines(text).map { it.second }.toSet()

    /**
     * The line under "Routes" in [text] that holds [route] (in its one written form), as the file writes it; null when none
     * does (plan 8E: the conversion's merge).
     */
    fun lineOf(text: String, route: String): String? = routeLines(text).firstOrNull { it.second == route }?.first

    // Each line under "Routes" in [text] that holds a route, as the file writes it, with its route in its one written form.
    private fun routeLines(text: String): List<Pair<String, String>> {
        val lines = text.lines().map { it.removeSuffix("\r") }
        val heading = lines.indexOfFirst { it.trim() == HEADING }
        if (heading < 0) return emptyList()
        return lines.drop(heading + 1).takeWhile { !it.startsWith("#") }.filter { it.startsWith(ITEM) }
            .mapNotNull { line -> RoutePath.parse(line.removePrefix(ITEM).replace(TAIL, ""))?.let { line to RoutePath.format(it) } }
    }
}
