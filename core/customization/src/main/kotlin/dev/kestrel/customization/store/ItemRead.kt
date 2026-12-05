package dev.kestrel.customization.store

import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillFormat
import dev.kestrel.customization.format.SkillLinks
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.FactsRead
import dev.kestrel.customization.memory.MemoryFormat
import dev.kestrel.customization.memory.MemoryRead

/**
 * How Kestrel reads an item's revision, by the item's kind (spec 22.3.5; plans 8E and 8F), which its path makes
 * ([ItemKinds.ofPath]). toString prints only the kind and the read's.
 */
sealed interface ItemRead {
    data class Instructions(val read: InstructionsRead) : ItemRead

    data class Memory(val read: MemoryRead) : ItemRead

    data class Facts(val read: FactsRead) : ItemRead

    /** A skill's `SKILL.md` (plan 8F). */
    data class Skill(val read: SkillRead) : ItemRead

    /** A routine's `routine.json` (plan 8F). */
    data class Routine(val read: RoutineRead) : ItemRead

    /** Any other file of a skill folder, and whether the model may read it when `SKILL.md` links to it ([SkillLinks.loadable]; plan 8F). */
    data class SkillFile(val loadable: Boolean) : ItemRead

    companion object {
        /** [bytes] at [path] as its kind reads them; null for a path that is no item's. */
        fun of(path: String, bytes: ByteArray): ItemRead? = when (val check = Layout.check(path)) {
            is PathCheck.Instructions -> Instructions(InstructionsFormat.read(path, bytes))
            is PathCheck.Memory -> Memory(MemoryFormat.read(path, bytes))
            is PathCheck.Skill -> Skill(SkillFormat.read(check, bytes))
            is PathCheck.Routine -> Routine(RoutineFormat.read(bytes))
            is PathCheck.SkillFile -> SkillFile(SkillLinks.loadable(check.file, bytes))
            is PathCheck.Refused -> if (ItemKinds.ofPath(path) == ItemKind.FACTS) Facts(FactsFormat.read(bytes)) else null
        }
    }
}
