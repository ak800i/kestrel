package dev.kestrel.eval.device

/** A node's bounds on the screen, in pixels, as a dump gives them: `[left,top][right,bottom]`. */
data class UiBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centre: Pair<Int, Int> get() = (left + right) / 2 to (top + bottom) / 2
}

/**
 * A node of a [UiDump] with the attributes that the evaluation reads, each decoded from XML: null when the node does not
 * have the attribute.
 */
data class UiNode(
    val text: String?,
    val description: String?,
    val packageName: String?,
    val resourceId: String?,
    val selected: Boolean,
    val scrollable: Boolean,
    val bounds: UiBounds?,
    val parent: Int?,
    val checked: Boolean?,
    val className: String? = null,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val enabled: Boolean = false,
)

/**
 * The screen as `uiautomator dump /dev/tty` gives it, which writes no file and keeps nothing on the device: the one reader
 * of those dumps (plan 9A, Task 1), for the folder picker, PCAPdroid's key and the Clock's alarm list. It is [complete]
 * only when the dump holds its whole hierarchy, so a dump that uiautomator could not take proves nothing. Reading the
 * screen unbinds Kestrel's accessibility service for a moment, so its caller waits for the binding again afterwards.
 */
class UiDump(val complete: Boolean, val nodes: List<UiNode>) {
    companion object {
        val COMMAND = listOf("uiautomator", "dump", "/dev/tty")

        fun read(device: Device): UiDump = parse(device.execOut(COMMAND))

        fun parse(text: String): UiDump {
            val complete = HIERARCHY_START in text && HIERARCHY_END in text
            val parents = ArrayDeque<Int>()
            val nodes = mutableListOf<UiNode>()
            for (node in NODE.findAll(text)) {
                if (node.value.startsWith("</")) {
                    parents.removeLastOrNull()
                    continue
                }
                val attributes = ATTRIBUTE.findAll(node.value).associate { it.groupValues[1] to decoded(it.groupValues[2]) }
                nodes += UiNode(
                    text = attributes["text"],
                    description = attributes["content-desc"],
                    packageName = attributes["package"],
                    resourceId = attributes["resource-id"],
                    selected = attributes["selected"] == "true",
                    scrollable = attributes["scrollable"] == "true",
                    bounds = attributes["bounds"]?.let(::bounds),
                    parent = parents.lastOrNull(),
                    checked = attributes["checked"]?.toBooleanStrictOrNull()?.takeIf { attributes["checkable"] == "true" },
                    className = attributes["class"],
                    clickable = attributes["clickable"] == "true",
                    longClickable = attributes["long-clickable"] == "true",
                    enabled = attributes["enabled"] == "true",
                )
                if (!node.value.endsWith("/>")) parents.addLast(nodes.lastIndex)
            }
            return UiDump(complete, nodes)
        }

        private fun bounds(text: String): UiBounds? = BOUNDS.matchEntire(text)?.groupValues?.drop(1)?.map(String::toInt)?.let { (left, top, right, bottom) -> UiBounds(left, top, right, bottom) }

        /** [text] with XML's entities and character references decoded; a reference to no character stays as written. */
        private fun decoded(text: String): String = ENTITY.replace(text) { match ->
            val name = match.groupValues[1]
            val code = when {
                name.startsWith("#x") || name.startsWith("#X") -> name.drop(2).toIntOrNull(HEX)
                name.startsWith("#") -> name.drop(1).toIntOrNull()
                else -> null
            }
            when {
                code != null && Character.isValidCodePoint(code) -> String(Character.toChars(code))
                code != null -> match.value
                else -> NAMED[name] ?: match.value
            }
        }

        private const val HIERARCHY_START = "<hierarchy"
        private const val HIERARCHY_END = "</hierarchy>"
        private const val HEX = 16
        private val NODE = Regex("</node\\s*>|<node\\b[^>]*>")
        private val ATTRIBUTE = Regex("\\s([\\w-]+)=\"([^\"]*)\"")
        private val BOUNDS = Regex("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]")
        private val ENTITY = Regex("&(#[xX][0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos);")
        private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")
    }
}
