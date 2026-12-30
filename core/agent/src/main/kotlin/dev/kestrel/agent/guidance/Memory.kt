package dev.kestrel.agent.guidance

import dev.kestrel.commands.text.LabelMatcher
import dev.kestrel.commands.text.MatchCandidate
import dev.kestrel.commands.text.MatchDecision
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.commands.text.Strictness

/**
 * One entry of the owner's memory (spec 22.3.5 and 22.5.5; plan 8E): an alias, which resolves names before
 * `find_contact`, `navigate` and a routine's slots and counts as a name for the allowance; a fact, which enters a run's
 * context when the command's words name its key; or a note, which its file's notes bring to the standing block or its
 * scope. Its texts are decoded (spec 22.3.3): a key or a value that its file wrote as a JSON string is here the string
 * that it names. toString prints only its kind and lengths.
 */
sealed interface MemoryEntry {
    /** The alias's or fact's key, by which a command names it; null for a note. */
    val key: String?

    /** The entry as a prompt and the write gate read it (spec 22.3.3): its key and value decoded, with its separator, or the note. */
    val decoded: String

    data class Alias(override val key: String, val value: String) : MemoryEntry {
        override val decoded: String get() = "$key → $value"

        override fun toString(): String = "Alias(key=${key.length}, value=${value.length})"
    }

    data class Fact(override val key: String, val value: String) : MemoryEntry {
        override val decoded: String get() = "$key = $value"

        override fun toString(): String = "Fact(key=${key.length}, value=${value.length})"
    }

    data class Note(val text: String) : MemoryEntry {
        override val key: String? get() = null

        override val decoded: String get() = text

        override fun toString(): String = "Note(${text.length})"
    }
}

/**
 * One pinned memory item (spec 22.5.5): a memory file, or the structured `facts` item ([structured]), at [path] in
 * [revision], with its [name] as the Memory tab shows it, where its notes and its whole text apply ([applies]: always
 * when the file has no `applyTo`, else its scopes), whether it is [private], and its [entries] in the file's order. The
 * store gives a command's memory in the store's order (spec 22.3.5: the `facts` items first, then the files by path),
 * which decides a key that two items define. [places] holds each entry's position in [revision], null for an entry that the
 * command itself wrote (spec 22.5.2), and is null itself while the entries are [revision]'s own. toString prints only kinds
 * and counts.
 */
class MemoryFile(
    val path: String,
    val revision: String,
    val name: String,
    val applies: Applies,
    val private: Boolean,
    val structured: Boolean,
    val entries: List<MemoryEntry>,
    private val places: List<Int?>? = null,
) {
    val reference: GuidanceReference get() = GuidanceReference(path, revision)

    /** The position in [revision] of the entry at [index] of [entries]; null for one that the command itself wrote. */
    fun pinnedIndex(index: Int): Int? = if (places == null) index else places[index]

    override fun toString(): String = "MemoryFile(structured=$structured, applies=$applies, private=$private, entries=${entries.size})"
}

/**
 * The one rule of the memory's keys (spec 22.3.5 and 22.5.5; plan 8E), which the run and the store's screen share: a key
 * that two items define counts where it comes first in the store's order ([byKey]), the others are shadowed ([shadowed]);
 * keys compare after `Normalizer`, and a command names a key when its words hold the key's words as a phrase by the strict
 * matcher ([names]), as 1.1.0's facts were named.
 */
object MemoryKeys {
    /** The keyed entries of [files], first in their order, by their folded keys. */
    fun byKey(files: List<MemoryFile>): Map<String, MemoryEntry> {
        val found = linkedMapOf<String, MemoryEntry>()
        for (entry in files.flatMap { it.entries }) entry.key?.let(Normalizer::normalize)?.let { found.putIfAbsent(it, entry) }
        return found
    }

    /** The entries of [files] that an earlier key shadows, by (path, index of the entry in its file). */
    fun shadowed(files: List<MemoryFile>): Set<Pair<String, Int>> {
        val seen = mutableSetOf<String>()
        val shadowed = mutableSetOf<Pair<String, Int>>()
        for (file in files) {
            file.entries.forEachIndexed { index, entry ->
                val key = entry.key?.let(Normalizer::normalize) ?: return@forEachIndexed
                if (!seen.add(key)) shadowed += file.path to index
            }
        }
        return shadowed
    }

    /** Whether the folded [words] hold [key]'s words as a phrase, by the strict matcher (design D22 of sub-project 5). */
    fun names(words: List<String>, key: String): Boolean {
        val keyWords = Normalizer.words(key)
        if (keyWords.isEmpty() || keyWords.size > words.size) return false
        return (0..words.size - keyWords.size).any { start -> decide(words.subList(start, start + keyWords.size).joinToString(" "), key) }
    }

    /** Whether [spoken] names [key] by the strict matcher. */
    fun decide(spoken: String, key: String): Boolean =
        LabelMatcher.decide(spoken, listOf(MatchCandidate("key", listOf(key))), Strictness.STRICT) is MatchDecision.Found
}

/**
 * A change of the owner's memory that the `memory` tool or Kestrel's own request proposes (spec 22.5.5; D44). Nothing is
 * written until Kestrel's code has checked it ([MemoryWrites.check]) and the owner said yes ([MemoryWrites.apply]).
 * toString prints only lengths.
 */
sealed interface MemoryChange {
    /** The model's `add`: [entry], one line as a memory file holds it, into the memory file named [file], asked for by [source]. */
    data class Add(val entry: String, val file: String = OWNER_FILE, val source: MemorySource) : MemoryChange {
        override fun toString(): String = "Add(entry=${entry.length}, file=${file.length}, source=$source)"
    }

    /** Kestrel's own "remember that [key] is [value]" (section 11.1): a fact, which the writer writes in its JSON string form when it needs one. */
    data class Remember(val key: String, val value: String) : MemoryChange {
        override fun toString(): String = "Remember(key=${key.length}, value=${value.length})"
    }

    /**
     * The model's `change`: the entry [entry] (its line, or an alias's or fact's key), first in the store's order, becomes
     * [replacement], one line, asked for by [source].
     */
    data class Change(val entry: String, val replacement: String, val source: MemorySource) : MemoryChange {
        override fun toString(): String = "Change(entry=${entry.length}, replacement=${replacement.length}, source=$source)"
    }

    /** The model's `remove` and Kestrel's own "forget": the entry [entry] (its line, or an alias's or fact's key), first in the store's order. */
    data class Remove(val entry: String) : MemoryChange {
        override fun toString(): String = "Remove(entry=${entry.length})"
    }

    /**
     * The owner's own entry [entry] at a target that he chose (plan 8E): typed after the text channel's "Edit…" in place of
     * what a question proposed, or on the Memory tab. It replaces the entry at [spot] while that item's revision is still
     * the spot's, so that an edited "remember" of a key that the memory has stays a change of that entry, never a second
     * definition that the first one shadows; without a [spot], it is added to the memory file at [path].
     */
    data class Edited(val entry: String, val path: String, val spot: MemorySpot?) : MemoryChange {
        override fun toString(): String = "Edited(entry=${entry.length}, spot=${spot != null})"
    }

    /**
     * The owner's deletion on the Memory tab of the entry at [spot] (plan 8E, Task 12's review M2), while that item's
     * revision is still the spot's: never an entry found by its text or key, which could be another entry of that key.
     */
    data class Deleted(val spot: MemorySpot) : MemoryChange {
        override fun toString(): String = "Deleted($spot)"
    }

    companion object {
        /** The memory file of `add` when the model names none: `memory/owner.md`. */
        const val OWNER_FILE = "owner"

        /** A memory file's name as `add` takes it: lower-case letters, digits and hyphens, as a path segment never holds more. */
        val FILE_NAME = Regex("[a-z0-9][a-z0-9-]{0,63}")
    }
}

/**
 * Who asked for the `memory` tool's `add` or `change` (spec 22.5.5 and 22.8.3; plan 8H, "Changes to the design" 21): the
 * owner's command, when the run's allowance holds [dev.kestrel.safety.Category.REMEMBERING] at that step
 * ([OWNER_ASKED], whose line is the owner's), or the model on its own ([MODEL_PROPOSED], whose line is learned). The run
 * sets it from its own record, never from the model's arguments. [wire] is its fixed word.
 */
enum class MemorySource(val wire: String) {
    OWNER_ASKED("owner-asked"),
    MODEL_PROPOSED("model-proposed"),
}

/**
 * Where a checked change acts (plan 8E): the entry at [index] of the item at [path] (the line's index in a memory file's
 * text, or the fact's index in a `facts` item), as the item's approved revision [base] holds it. An edit of the change
 * acts there again, only while [base] is still the item's approved revision. toString prints only the index.
 */
data class MemorySpot(val path: String, val index: Int, val base: String) {
    override fun toString(): String = "MemorySpot(index=$index)"
}

/**
 * What a checked change does (plan 8E), with the data that each effect needs and no other: it adds an entry ([Add]),
 * replaces the entry [Replace.previous] at its [Replace.spot], or removes the entry at its [Remove.spot]. toString prints
 * no entry's text.
 */
sealed interface MemoryEffect {
    data object Add : MemoryEffect

    data class Replace(val previous: String, val spot: MemorySpot) : MemoryEffect {
        override fun toString(): String = "Replace(previous=${previous.length}, spot=$spot)"
    }

    data class Remove(val spot: MemorySpot) : MemoryEffect
}

/** Why Kestrel's code refused a proposed change of the memory (spec 22.5.5), by a fixed word, with its [reason] for the model. */
enum class MemoryRefusal(val wire: String, val reason: String) {
    EMPTY("empty", "the entry is empty"),
    NOT_ONE_LINE("not-one-line", "an entry is one line"),
    TOO_LONG("too-long", "an entry has at most 1,000 characters"),
    UNREADABLE("unreadable", "Kestrel cannot read the entry's JSON string"),
    PLACEHOLDER("placeholder", "an entry holds no placeholder such as [OTP_1]"),
    SECRET("secret", "it holds what looks like a code, a card number or a token, which Kestrel never keeps in memory"),
    FILE_FULL("file-full", "the memory file would pass 64 KB"),
    BAD_FILE("bad-file", "a memory file's name is lower-case letters, digits and hyphens"),
    FILE_NOT_USED("file-not-used", "Kestrel cannot read that memory file, so it does not change it"),
    NO_SUCH_ENTRY("no-such-entry", "the owner's memory holds no such entry"),
    SAME("same", "the new entry is the same as the old one"),
    STRUCTURED("structured", "an entry saved before 1.2.0 stays an alias or a fact"),
    CHANGED("changed", "the memory changed since the question; ask again"),
    NO_MEMORY("no-memory", "this task has no memory"),
    ;

    companion object {
        fun of(wire: String): MemoryRefusal? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * What Kestrel's code made of a proposed change (spec 22.5.5): [Ready] to ask the owner about, or [Refused] with its
 * reason. [Ready] holds the item's new bytes, which [MemoryWrites.apply] commits only while the item's approved revision
 * is still [base] ([item] null for a new file), so that the owner approves exactly what his question showed.
 */
sealed interface MemoryCheck {
    /**
     * The change [change] of the item at [path], which has the [effect] that the question names, at a spot in that item:
     * [shown] is the entry as the question names it (the new entry, or the one that goes), and [bytes] the item's whole
     * new content.
     */
    class Ready(
        val change: MemoryChange,
        val effect: MemoryEffect,
        val path: String,
        val shown: String,
        val item: String?,
        val base: String?,
        val bytes: ByteArray,
    ) : MemoryCheck {
        init {
            val spot = when (effect) {
                MemoryEffect.Add -> null
                is MemoryEffect.Replace -> effect.spot
                is MemoryEffect.Remove -> effect.spot
            }
            require(spot == null || spot.path == path) { "a checked change acts in its own item" }
        }

        /**
         * The owner's typed [text] in place of this change (the text channel's "Edit…"), at the same target: the entry at
         * the replacement's spot, or the file at [path] for an addition; a removal has no entry to edit, so it is null.
         */
        fun edited(text: String): MemoryChange? = when (effect) {
            MemoryEffect.Add -> MemoryChange.Edited(text, path, null)
            is MemoryEffect.Replace -> MemoryChange.Edited(text, path, effect.spot)
            is MemoryEffect.Remove -> null
        }

        override fun toString(): String = "Ready($change, effect=$effect, new=${item == null}, shown=${shown.length}, bytes=${bytes.size})"
    }

    data class Refused(val reason: MemoryRefusal) : MemoryCheck
}

/** What [MemoryWrites.apply] did: the item at [Done.path] has its new revision, or the item [Changed] since the check. */
sealed interface MemoryWrite {
    data class Done(val path: String) : MemoryWrite {
        override fun toString(): String = "Done(path=${path.length})"
    }

    data object Changed : MemoryWrite

    data class Refused(val reason: MemoryRefusal) : MemoryWrite
}

/** Who makes a checked change (spec 22.3.4): Kestrel after the owner's yes (its own revision), or the owner on the Memory tab. */
enum class MemoryAuthor { KESTREL, OWNER }

/**
 * The owner's memory as a command may change it (spec 22.5.5; D44): every change is checked by Kestrel's code first and
 * written only after the owner's yes, against the store's approved memory now, not the command's pin. `:core:customization`'s
 * `MemoryWriter` implements it for a context's store.
 */
interface MemoryWrites {
    suspend fun check(change: MemoryChange): MemoryCheck

    suspend fun apply(ready: MemoryCheck.Ready, author: MemoryAuthor): MemoryWrite
}

/** The writes of a round without memory: every change is refused. */
object NoMemoryWrites : MemoryWrites {
    override suspend fun check(change: MemoryChange): MemoryCheck = MemoryCheck.Refused(MemoryRefusal.NO_MEMORY)

    override suspend fun apply(ready: MemoryCheck.Ready, author: MemoryAuthor): MemoryWrite = MemoryWrite.Refused(MemoryRefusal.NO_MEMORY)
}
