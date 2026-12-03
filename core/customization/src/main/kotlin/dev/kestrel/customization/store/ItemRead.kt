package dev.kestrel.customization.store

import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.FactsRead
import dev.kestrel.customization.memory.MemoryFormat
import dev.kestrel.customization.memory.MemoryRead

/** How Kestrel reads an item's revision, by the item's kind (spec 22.3.5; plan 8E). toString prints only the kind and the read's. */
sealed interface ItemRead {
    data class Instructions(val read: InstructionsRead) : ItemRead

    data class Memory(val read: MemoryRead) : ItemRead

    data class Facts(val read: FactsRead) : ItemRead

    companion object {
        /** [bytes] at [path] as its kind reads them; null for a path that is no item's. */
        fun of(path: String, bytes: ByteArray): ItemRead? = when (ItemKinds.ofPath(path)) {
            ItemKind.INSTRUCTIONS -> Instructions(InstructionsFormat.read(path, bytes))
            ItemKind.MEMORY -> Memory(MemoryFormat.read(path, bytes))
            ItemKind.FACTS -> Facts(FactsFormat.read(bytes))
            null -> null
        }
    }
}
