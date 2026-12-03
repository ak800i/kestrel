package dev.kestrel.customization.gate

import dev.kestrel.customization.format.FrontMatterValues
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.ValuesRead
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.MemoryFormat

/**
 * The write gate's decoded reading of a path's text (spec 22.3.3; plan 8E): a memory file's entries and a `facts` item's
 * values decoded, any other Markdown file's front matter, nothing for another file. It keeps the reading's three answers
 * apart, so that [WriteGate] fails closed on [ValuesRead.Unreadable] and reads the grouped values of [ValuesRead.Values];
 * the one rule that the gate and any diagnostic of the decoded form share.
 */
object GateReading {
    private const val MARKDOWN = ".md"

    fun of(path: String, text: String): ValuesRead = when {
        Layout.check(path) is PathCheck.Memory -> MemoryFormat.values(text)
        Layout.factsName(path) != null -> FactsFormat.values(text)
        path.endsWith(MARKDOWN) -> FrontMatterValues.of(text)
        else -> ValuesRead.None
    }
}
