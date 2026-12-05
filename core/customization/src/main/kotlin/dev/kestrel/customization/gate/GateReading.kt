package dev.kestrel.customization.gate

import dev.kestrel.customization.format.FrontMatterValues
import dev.kestrel.customization.format.JsonValues
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.TextForm
import dev.kestrel.customization.format.ValuesRead
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.MemoryFormat

/**
 * The write gate's decoded reading of a path's text (spec 22.3.3; plans 8E and 8F): a memory file's entries and a `facts`
 * item's values decoded, every string and number of a JSON file of a skill folder (its `routine.json` and any other
 * `.json` file, "Changes to the design" 9 of plan 8F), any other Markdown file's front matter, nothing for another file.
 * A file's form is [TextForm]'s, the one rule by which a prompt reads a skill's file too
 * ([dev.kestrel.customization.format.SkillFileText]). It keeps the reading's three answers apart, so that [WriteGate]
 * fails closed on [ValuesRead.Unreadable] and reads the grouped values of [ValuesRead.Values]; the one rule that the gate
 * and any diagnostic of the decoded form share.
 */
object GateReading {
    fun of(path: String, text: String): ValuesRead = when {
        Layout.check(path) is PathCheck.Memory -> MemoryFormat.values(text)
        Layout.factsName(path) != null -> FactsFormat.values(text)
        else -> when (TextForm.of(path)) {
            TextForm.JSON -> if (Layout.skillOf(path) != null) JsonValues.of(text) else ValuesRead.None
            TextForm.MARKDOWN -> FrontMatterValues.of(text)
            TextForm.PLAIN -> ValuesRead.None
        }
    }
}
