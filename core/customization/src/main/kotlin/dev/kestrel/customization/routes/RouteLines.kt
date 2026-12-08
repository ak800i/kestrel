package dev.kestrel.customization.routes

import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.agent.memory.RouteStep
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.FrontMatter
import dev.kestrel.customization.format.Layout

/**
 * The one rule of a route's line (spec 22.5.7; plan 8E): `- <path> (version <version>, <language>)` under the heading
 * "Routes" of `instructions/apps/<package>.instructions.md`, whose `applyTo` names the app. A first route makes the file;
 * a later one goes after the last line under the heading, and the owner's other text stays as it is. The section "Routes"
 * is only ever in the file's body after its front matter ([FrontMatter.parts]), for every reader and writer (plan 8H's
 * whole-plan review), so that a YAML comment "## Routes" in the front matter is no heading; a writer keeps the front matter
 * byte for byte.
 */
object RouteLines {
    const val HEADING = "## Routes"
    private const val APPS = "instructions/apps/"
    private const val ITEM = "- "
    private const val TAIL_START = " ("
    private const val TAIL_END = ")"

    fun path(packageName: String): String = "$APPS$packageName${Layout.SUFFIX}"

    /** The app whose file [path] is ([path]'s inverse; plan 8H), or null for any other path. */
    fun packageOf(path: String): String? {
        if (!path.startsWith(APPS) || !path.endsWith(Layout.SUFFIX)) return null
        return path.substring(APPS.length, path.length - Layout.SUFFIX.length).takeIf { it.isNotEmpty() && '/' !in it }
    }

    /**
     * A route's line: [path], in its one written form, and its [version] and [language] in parentheses, each left out
     * when it is missing or is no [tailValue]. The version is written as it is, parentheses and commas included, because
     * [routes] finds the tail by the path's structure ([split]), never by what the tail holds.
     */
    fun line(path: String, version: String?, language: String?): String {
        require(RoutePath.parse(path)?.let(RoutePath::format) == path) { "A route's line holds a path in its one written form" }
        val tail = listOfNotNull(tailValue(version)?.let { "version $it" }, tailValue(language)).joinToString(", ")
        return ITEM + path + if (tail.isEmpty()) "" else TAIL_START + tail + TAIL_END
    }

    /**
     * [text] when a line's tail may hold it, else null (plan 8E's final fix round): a version is the app's own versionName
     * and a language comes from the phone, and neither is checked where it comes from, so each is written only when it is
     * one line ([Normalizer.isLineBreak]) of at most [TAIL_VALUE_LIMIT] characters, not blank, without a control
     * character or a hidden one ([Normalizer.isHidden]), so that no value can add a line or hide a character in the
     * owner's instructions.
     */
    fun tailValue(text: String?): String? = text?.takeIf { value ->
        value.isNotBlank() && value.codePointCount(0, value.length) <= TAIL_VALUE_LIMIT &&
            value.codePoints().noneMatch { Character.isISOControl(it) || Normalizer.isLineBreak(it) || Normalizer.isHidden(it) }
    }

    /** The most characters of a version or a language in a line's tail. */
    const val TAIL_VALUE_LIMIT = 40

    /**
     * [text] with [line] after the last line under "Routes" of its body, its front matter as it is; the app's new file for a
     * null [text]. A body without "Routes" gets the section at its end, after a blank line when anything comes before it.
     */
    fun withRoute(text: String?, packageName: String, line: String): String {
        if (text == null) return "---\napplyTo: 'app:$packageName'\n---\n$HEADING\n$line\n"
        val end = if ("\r\n" in text) "\r\n" else "\n"
        val front = FrontMatter.parts(text)
        val lines = front.body.split("\n").map { it.removeSuffix("\r") }.toMutableList()
        val section = section(lines)
        if (section == null) {
            val before = front.body.trimEnd('\r', '\n')
            // A front matter that the text ends with, without a line end, is ended by one before the section.
            val start = if (front.head.isEmpty() || front.head.endsWith("\n")) front.head else front.head + end
            val gap = when {
                before.isNotEmpty() -> before + end + end
                front.head.isNotEmpty() -> end
                else -> ""
            }
            return start + gap + HEADING + end + line + end
        }
        val after = section.drop(1).lastOrNull { lines[it].startsWith(ITEM) } ?: section.first
        lines.add(after + 1, line)
        return front.head + lines.joinToString(end)
    }

    /** The paths of the routes under "Routes" in [text]'s body, each in its one written form. */
    fun routes(text: String): Set<String> = routeLines(text).map { it.second }.toSet()

    /** Whether a line under "Routes" in [text] holds [route], by the route's identity ([RoutePath.key]). */
    fun holds(text: String, route: String): Boolean = lineOf(text, route) != null

    /**
     * The line under "Routes" in [text] that holds [route], by the route's identity ([RoutePath.key]), as the file writes
     * it; null when none does (plan 8E: the conversion's merge).
     */
    fun lineOf(text: String, route: String): String? {
        val key = RoutePath.key(route) ?: return null
        return routeLines(text).firstOrNull { RoutePath.key(it.second) == key }?.first
    }

    /** The lines under "Routes" in [text] that hold a route, each as the file writes it, in order (plan 8H: the route lines' units). */
    fun lines(text: String): List<String> = routeLines(text).map { it.first }

    /**
     * [text] without the route lines under "Routes" that [drop] names, each as [lines] gives it, every other line and line
     * end as it is (plan 8H: the learning loop's expiry of a route line).
     */
    fun without(text: String, drop: (String) -> Boolean): String {
        val front = FrontMatter.parts(text)
        val ended = front.body.split("\n")
        val lines = ended.map { it.removeSuffix("\r") }
        val section = section(lines) ?: return text
        val gone = section.drop(1).filter { index -> lines[index].let { it.startsWith(ITEM) && split(it.removePrefix(ITEM)) != null && drop(it) } }.toSet()
        return front.head + ended.filterIndexed { index, _ -> index !in gone }.joinToString("\n")
    }

    /**
     * The lines of [text]'s body outside "Routes", without their line ends (plan 8H): every line after the front matter but
     * the heading "Routes" and the lines under it up to the next heading.
     */
    fun outside(text: String): List<String> {
        val lines = bodyLines(text)
        val section = section(lines) ?: return lines
        return lines.filterIndexed { index, _ -> index !in section }
    }

    /** Whether [line] is a heading, which ends the section "Routes". */
    fun isHeading(line: String): Boolean = line.startsWith("#")

    // Each line under "Routes" in [text] that holds a route, as the file writes it, with its route in its one written form.
    private fun routeLines(text: String): List<Pair<String, String>> {
        val lines = bodyLines(text)
        val section = section(lines) ?: return emptyList()
        return lines.slice(section).drop(1).filter { it.startsWith(ITEM) }
            .mapNotNull { line -> split(line.removePrefix(ITEM))?.let { line to RoutePath.format(it) } }
    }

    // The lines of [text]'s body, after its front matter, without their line ends.
    private fun bodyLines(text: String): List<String> = FrontMatter.parts(text).body.lines().map { it.removeSuffix("\r") }

    // The indices of the section "Routes" in [lines]: its heading and the lines under it up to the next heading.
    private fun section(lines: List<String>): IntRange? {
        val start = lines.indexOfFirst { it.trim() == HEADING }
        if (start < 0) return null
        val next = (start + 1 until lines.size).firstOrNull { isHeading(lines[it]) } ?: lines.size
        return start until next
    }

    // The one reading of a line's content, the inverse of [line]: its route's steps, followed by nothing or by a tail in
    // parentheses. A step ends with a quote or is `back`, and a label holds no quote, so the tail starts at the first " ("
    // whose text before it is a whole path; the tail may hold anything, as a version name does.
    private fun split(content: String): List<RouteStep>? {
        RoutePath.parse(content)?.let { return it }
        if (!content.endsWith(TAIL_END)) return null
        var start = content.indexOf(TAIL_START)
        while (start >= 0) {
            RoutePath.parse(content.substring(0, start))?.let { return it }
            start = content.indexOf(TAIL_START, start + 1)
        }
        return null
    }
}
