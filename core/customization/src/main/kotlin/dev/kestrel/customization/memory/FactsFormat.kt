package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.customization.format.ValuesRead
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** A stored fact's kind, by its fixed word (spec 22.5.6). */
@Serializable
enum class FactWord {
    @SerialName("alias")
    ALIAS,

    @SerialName("fact")
    FACT,
}

/**
 * One of 1.1.0's facts as the `facts` item keeps it (spec 22.5.6): its [key], [value], [kind] and the time that it was
 * saved ([created], epoch milliseconds), as it was, with no limit on its length. toString prints only lengths.
 */
@Serializable
data class StoredFact(val key: String, val value: String, val kind: FactWord, val created: Long) {
    override fun toString(): String = "StoredFact(key=${key.length}, value=${value.length}, kind=$kind)"
}

/** A `facts` item's content as read: its facts in order, or [Unreadable] in a format that this version cannot read. */
sealed interface FactsRead {
    data class Used(val facts: List<StoredFact>) : FactsRead {
        override fun toString(): String = "Used(${facts.size})"
    }

    data object Unreadable : FactsRead
}

/**
 * The structured `facts` item (spec 22.3.1 and 22.5.6; plan 8E): `{"format":1,"facts":[…]}`, each fact in 1.1.0's
 * fields with its kind by a fixed word. Kestrel reads its entries exactly as a memory file's ([entries]), and the write
 * gate reads its values decoded ([values]); it never leaves the store, because its revisions are private.
 */
object FactsFormat {
    const val FORMAT = 1

    @Serializable
    private class Stored(val format: Int, val facts: List<StoredFact>)

    private val json = Json { encodeDefaults = true }

    fun write(facts: List<StoredFact>): ByteArray = json.encodeToString(Stored.serializer(), Stored(FORMAT, facts)).encodeToByteArray()

    fun read(bytes: ByteArray): FactsRead = try {
        val stored = json.decodeFromString(Stored.serializer(), bytes.decodeToString(throwOnInvalidSequence = true))
        if (stored.format == FORMAT) FactsRead.Used(stored.facts) else FactsRead.Unreadable
    } catch (e: SerializationException) {
        FactsRead.Unreadable
    } catch (e: IllegalArgumentException) {
        FactsRead.Unreadable
    } catch (e: CharacterCodingException) {
        FactsRead.Unreadable
    }

    fun entries(facts: List<StoredFact>): List<MemoryEntry> = facts.map { fact ->
        when (fact.kind) {
            FactWord.ALIAS -> MemoryEntry.Alias(fact.key, fact.value)
            FactWord.FACT -> MemoryEntry.Fact(fact.key, fact.value)
        }
    }

    /** [entry] as a stored fact saved at [created], [entries]' inverse; null for a note, which a `facts` item never holds. */
    fun fact(entry: MemoryEntry, created: Long): StoredFact? = when (entry) {
        is MemoryEntry.Alias -> StoredFact(entry.key, entry.value, FactWord.ALIAS, created)
        is MemoryEntry.Fact -> StoredFact(entry.key, entry.value, FactWord.FACT, created)
        is MemoryEntry.Note -> null
    }

    /** The gate's decoded reading: each fact's key and value. */
    fun values(text: String): ValuesRead = when (val read = read(text.encodeToByteArray())) {
        is FactsRead.Used -> ValuesRead.Values(read.facts.map { listOf(it.key, it.value) }, escapes = 0)
        FactsRead.Unreadable -> ValuesRead.Unreadable
    }
}
