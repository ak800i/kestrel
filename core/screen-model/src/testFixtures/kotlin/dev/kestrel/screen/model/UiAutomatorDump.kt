package dev.kestrel.screen.model

import dev.kestrel.screen.read.NodeData
import dev.kestrel.screen.read.SnapshotBuilder
import dev.kestrel.screen.read.WindowData
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A screen that `uiautomator dump` recorded on a device, read as Kestrel's snapshot of one active application window
 * (plan 8C): every node is an element in the dump's order, with the nearest node above it as its parent, the key
 * `<package>|<index>`, and its text, or else its content description, as its label. The recordings are this module's
 * test fixtures' resources, which hold no data of the owner's.
 */
object UiAutomatorDump {
    /** Replay the recorded tree through the same visibility and label rules as a live window. */
    fun snapshot(dump: ScreenSnapshot): ScreenSnapshot {
        val window = dump.windows.single()
        val children = dump.elements.indices.groupBy { dump.elements[it].parent }
        fun node(index: Int): NodeData = with(dump.elements[index]) {
            val element = this
            val nested = children[index].orEmpty()
            object : NodeData {
                override val packageName = element.packageName
                override val className = element.className
                override val text = element.text
                override val contentDescription = element.contentDescription
                override val hint = element.hint
                override val supplementalDescription = element.supplementalDescription
                override val stateDescription = element.stateDescription
                override val viewId = element.viewId
                override val bounds = element.bounds
                override val visible = true
                override val enabled = element.enabled
                override val clickable = element.clickable
                override val longClickable = element.longClickable
                override val editable = element.editable
                override val checkable = element.checkable
                override val checked = element.checked
                override val scrollable = element.scrollable
                override val focused = element.focused
                override val selected = element.selected
                override val password = element.password
                override val phone = element.phone
                override val dataSensitive = element.dataSensitive
                override val slider = element.slider
                override val hasRange = false
                override val actions = element.actions
                override val childCount = nested.size
                override fun child(index: Int) = node(nested[index])
            }
        }
        val recorded = object : WindowData {
            override val id = window.id
            override val kind = window.kind
            override val isOverlay = false
            override val title = window.title
            override val bounds = window.bounds
            override val layer = window.layer
            override val active = window.active
            override val focused = window.focused
            override val root = node(children.getValue(null).single())
        }
        return SnapshotBuilder(clock = { dump.takenAtMillis }).build(listOf(recorded)).snapshot
    }

    /** kestrel-api37's Settings page [page] (`main`, `main-scrolled`, `accessibility`, `security`, `device-admin`, `passwords`). */
    fun settingsApi37(page: String): ScreenSnapshot = read("settings-api37/$page.xml")

    /** The A71's Samsung Settings page [page] (`main`, `wifi`, `bluetooth`, `display`, `sound`), scrubbed to its heading (plan 9C, Task 19). */
    fun settingsA71(page: String): ScreenSnapshot = read("settings-a71/$page.xml")

    /** The recording at [resource], relative to this package's resources. */
    fun read(resource: String, omitRedacted: Boolean = false): ScreenSnapshot {
        val stream = UiAutomatorDump::class.java.getResourceAsStream(resource) ?: throw IllegalArgumentException("No recording $resource")
        val document = stream.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
        val elements = mutableListOf<ScreenElement>()
        fun walk(node: Element, parent: Int?) {
            if (omitRedacted && node.attributes.length == 1 && node.hasAttribute("resource-id") && !node.hasChildNodes()) return
            val index = elements.size
            elements += element(node, index, parent)
            children(node).forEach { walk(it, index) }
        }
        children(document.documentElement).forEach { walk(it, null) }
        val root = elements.first()
        val window = WindowSummary(WINDOW, WindowKind.APPLICATION, root.packageName, null, root.bounds, active = true)
        return ScreenSnapshot(0, listOf(window), elements)
    }

    private fun children(node: Element): List<Element> =
        (0 until node.childNodes.length).map { node.childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == "node" }

    private fun element(node: Element, index: Int, parent: Int?): ScreenElement {
        fun text(name: String) = node.getAttribute(name).takeIf { it.isNotEmpty() }
        fun flag(name: String) = node.getAttribute(name) == "true"
        val packageName = text("package")
        val bounds = BOUNDS.matchEntire(node.getAttribute("bounds"))?.groupValues?.drop(1)?.map(String::toInt)
            ?: throw IllegalArgumentException("A node without bounds")
        return ScreenElement(
            key = "$packageName|$index",
            windowId = WINDOW,
            parent = parent,
            packageName = packageName,
            className = text("class"),
            text = text("text"),
            contentDescription = text("content-desc"),
            viewId = text("resource-id"),
            label = text("text") ?: text("content-desc"),
            bounds = IntRect(bounds[0], bounds[1], bounds[2], bounds[3]),
            clickable = flag("clickable"),
            longClickable = flag("long-clickable"),
            checkable = flag("checkable"),
            checked = flag("checked"),
            scrollable = flag("scrollable"),
            focused = flag("focused"),
            selected = flag("selected"),
            password = flag("password"),
            enabled = flag("enabled"),
        )
    }

    private const val WINDOW = 1
    private val BOUNDS = Regex("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]")
}
