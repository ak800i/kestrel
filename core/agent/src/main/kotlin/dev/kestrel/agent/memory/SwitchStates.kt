package dev.kestrel.agent.memory

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.SystemUiIds

/**
 * What an element that a tap acts on shows of being on or off (spec 11.9, 1.4.1): a switch, a check box or a radio button
 * by itself, a row by the one that stands in it, and a tile by its state's words, because One UI's tiles are not checkable
 * and tell their state only as text ("Bluetooth,Off,Button").
 */
internal object SwitchStates {
    /** [on] is null when the element has a state that Kestrel cannot read; [own] when the element itself is checkable, so that a tap can only change it. */
    data class Reading(val on: Boolean?, val own: Boolean, val radio: Boolean)

    /** What the element with [key] shows in [snapshot], or null when it has no state or is not on the screen. */
    fun of(snapshot: ScreenSnapshot, key: String): Reading? {
        val index = snapshot.elements.indexOfFirst { it.key == find(snapshot, key) }
        val element = snapshot.elements.getOrNull(index) ?: return null
        if (element.checkable) return Reading(element.checked, own = true, radio = element.isRadio)
        val inside = snapshot.elements.indices.filter { snapshot.elements[it].checkable && index in ScreenTree.ancestors(snapshot, it) }.map { snapshot.elements[it] }
        if (inside.isNotEmpty()) return Reading(inside.singleOrNull()?.checked, own = false, radio = inside.all { it.isRadio })
        val described = element.stateDescription?.takeIf { it.isNotBlank() }
        // A tile's label may hold its state, and its description always is one, also when Kestrel cannot read it.
        val tile = element.packageName == SystemUiIds.PACKAGE
        val labelled = if (tile) element.label.orEmpty().split(',').drop(1) else emptyList()
        val states = (described?.split(',').orEmpty() + labelled).mapNotNull(::state).toSet()
        if (states.isEmpty() && (described == null || !tile)) return null
        return Reading(states.singleOrNull(), own = false, radio = false)
    }

    /** The key in [snapshot] of the element that had [key]: a label that holds the element's state changes with it. */
    fun find(snapshot: ScreenSnapshot, key: String): String? {
        if (snapshot.element(key) != null) return key
        val label = label(key)?.takeIf(::stateful) ?: return null
        return snapshot.elements.map { it.key }.singleOrNull { other -> label(other)?.let { other.replace(it, "") == key.replace(label, "") && name(it) == name(label) } == true }
    }

    /** [label] without its state and the word for its kind: "Bluetooth" of "Bluetooth,Off,Button". */
    fun name(label: String): String =
        if (!stateful(label)) label else label.split(',').filter { state(it) == null }.joinToString(" ") { it.trim().removePrefix("Button") }.split(' ').filter { it.isNotEmpty() }.distinct().joinToString(" ")

    /** Whether [className] is a switch's, a check box's or a radio button's, which a tap switches. */
    fun switches(className: String?): Boolean = className != null && SWITCHES.any { it in className }

    private val ScreenElement.isRadio: Boolean get() = className?.contains("RadioButton") == true

    private fun stateful(label: String): Boolean = label.split(',').drop(1).any { state(it) != null }

    private fun state(text: String): Boolean? = when (Normalizer.normalize(text)) {
        in ON -> true
        in OFF -> false
        else -> null
    }

    // The label in a key ([ScreenElement]): "package|viewId|label|class|position".
    private fun label(key: String): String? = key.split('|').takeIf { it.size >= 5 }?.let { it.subList(2, it.size - 2).joinToString("|") }

    private val ON = setOf("on", "turned on", "enabled", "active", "checked", "ukljuceno")
    private val OFF = setOf("off", "turned off", "disabled", "inactive", "not checked", "unchecked", "iskljuceno")
    private val SWITCHES = listOf("Switch", "CheckBox", "RadioButton", "ToggleButton", "CheckedTextView")
}
