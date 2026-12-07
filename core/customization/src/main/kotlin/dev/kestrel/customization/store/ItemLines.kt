package dev.kestrel.customization.store

import dev.kestrel.customization.format.FrontMatter
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.MemoryFiles
import dev.kestrel.customization.routes.RouteLines

/**
 * The one reading of the units that an item's revision holds (spec 22.8.2 and 22.8.3; plan 8H, decisions 2 and 24): a
 * memory file's or a `facts` item's entries, an app file's route lines, and whether an instructions file has text of its own.
 */
object ItemLines {
    /**
     * The units of an item's revision: its memory [entries], each as its canonical line ([EntryText.line]) in
     * `MemoryFile.entries`' order; its route lines ([routes]) under "Routes", each as the file writes it; and whether it
     * has text of its own ([own]). toString prints only counts.
     */
    class Lines(val entries: List<String>, val routes: List<String>, val own: Boolean) {
        override fun toString(): String = "Lines(entries=${entries.size}, routes=${routes.size}, own=$own)"
    }

    private val NONE = Lines(emptyList(), emptyList(), own = false)

    /**
     * The units of [bytes] at [path]; none for a skill's files and for a path that is no item's. An instructions file is
     * read here once, not through [ItemRead.of], because its units are in its text whether Kestrel uses the file or not,
     * so that a front matter that the owner broke for a while keeps its lines' identities.
     */
    fun of(path: String, bytes: ByteArray): Lines {
        if (Layout.check(path) is PathCheck.Instructions) return instructions(path, bytes)
        return when (val read = ItemRead.of(path, bytes)) {
            is ItemRead.Memory, is ItemRead.Facts -> Lines(MemoryFiles.entries(read).map { EntryText.line(it.entry) }, emptyList(), own = false)
            is ItemRead.Instructions, is ItemRead.Skill, is ItemRead.Routine, is ItemRead.SkillFile, null -> NONE
        }
    }

    // An app file's route lines and its own text outside "Routes", by RouteLines' one rule of the section; any other
    // instructions file's own text. Both come from its body after its front matter ([FrontMatter.parts]), so that nothing
    // in the front matter reads as a heading or a line.
    private fun instructions(path: String, bytes: ByteArray): Lines {
        val text = (TextFile.read(bytes) as? TextRead.Text)?.text ?: return NONE
        return if (RouteLines.packageOf(path) != null) {
            Lines(emptyList(), RouteLines.lines(text), own(RouteLines.outside(text)))
        } else {
            Lines(emptyList(), emptyList(), own(FrontMatter.parts(text).body.lines()))
        }
    }

    // An instructions file's own text (decision 2): a non-blank line that is no heading; "Routes" is left out of an app file
    // before, because only an app file's "Routes" holds route lines, which are units of their own.
    private fun own(lines: List<String>): Boolean = lines.any { it.isNotBlank() && !RouteLines.isHeading(it) }
}
