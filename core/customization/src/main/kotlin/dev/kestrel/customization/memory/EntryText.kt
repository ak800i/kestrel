package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.customization.format.Limits
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** What an entry's text reads as: an [Entry], or [Unreadable] when a keyed entry's JSON string does not decode. */
sealed interface EntryParse {
    data class Entry(val entry: MemoryEntry) : EntryParse {
        override fun toString(): String = "Entry($entry)"
    }

    data object Unreadable : EntryParse
}

/**
 * The one rule of a memory entry's text, without its "- " (spec 22.3.5; plan 8E): an alias `<key> → <value>` (or `->`), a
 * fact `<key> = <value>`, each separator between spaces, or a note. A key or a value that holds `=`, `→`, `->`, `"`, a
 * line break or outer spaces, or is empty, is written as a JSON string literal ([written]), and [parse] reads both forms.
 * A keyed entry whose JSON string does not decode is [EntryParse.Unreadable]: no reader can tell what it holds, so the
 * write gate refuses it and no prompt reads it.
 */
object EntryText {
    /** An entry's text has at most this many characters (spec 22.3.6). */
    const val LIMIT = Limits.ENTRY

    const val ALIAS = " → "
    const val FACT = " = "
    private const val ASCII_ALIAS = " -> "
    private val SEPARATORS = listOf(ALIAS, ASCII_ALIAS, FACT)
    private val MARKS = listOf("=", "→", "->", "\"", "\n", "\r")
    private val json = Json

    fun parse(text: String): EntryParse {
        val line = text.trim()
        if (line.startsWith('"')) {
            val end = literalEnd(line) ?: return EntryParse.Entry(MemoryEntry.Note(line))
            val separator = SEPARATORS.firstOrNull { line.startsWith(it, end + 1) } ?: return EntryParse.Entry(MemoryEntry.Note(line))
            val key = decode(line.substring(0, end + 1)) ?: return EntryParse.Unreadable
            return keyed(key, separator, line.substring(end + 1 + separator.length))
        }
        val (at, separator) = SEPARATORS.mapNotNull { s -> line.indexOf(s).takeIf { it > 0 }?.let { it to s } }.minByOrNull { it.first }
            ?: return EntryParse.Entry(MemoryEntry.Note(line))
        return keyed(line.substring(0, at).trim(), separator, line.substring(at + separator.length))
    }

    /** [entry] in its one written form, each key and value as a JSON string when it needs one. */
    fun written(entry: MemoryEntry): String = when (entry) {
        is MemoryEntry.Alias -> quoted(entry.key) + ALIAS + quoted(entry.value)
        is MemoryEntry.Fact -> quoted(entry.key) + FACT + quoted(entry.value)
        is MemoryEntry.Note -> entry.text
    }

    /** [entry] as a memory file's line: `- ` and its written form. */
    fun line(entry: MemoryEntry): String = lineOf(written(entry))

    /** An entry's [written] form as a memory file's line, as [line] writes it. */
    fun lineOf(written: String): String = "- $written"

    /** Whether [part] must be written as a JSON string (spec 22.3.5). */
    fun needsQuoting(part: String): Boolean = part.isEmpty() || part != part.trim() || MARKS.any { it in part }

    private fun quoted(part: String): String = if (needsQuoting(part)) json.encodeToString(String.serializer(), part) else part

    // A keyed entry: its value is a JSON string that ends the line, or the rest of the line as written.
    private fun keyed(key: String, separator: String, rest: String): EntryParse {
        val raw = rest.trim()
        val value = if (raw.startsWith('"')) {
            val end = literalEnd(raw)
            if (end != raw.length - 1) return EntryParse.Unreadable
            decode(raw) ?: return EntryParse.Unreadable
        } else {
            raw
        }
        if (key.isEmpty()) return EntryParse.Unreadable
        return EntryParse.Entry(if (separator == FACT) MemoryEntry.Fact(key, value) else MemoryEntry.Alias(key, value))
    }

    // The index of the quote that closes the JSON string that [text] starts with, or null when it does not close.
    private fun literalEnd(text: String): Int? {
        var at = 1
        while (at < text.length) {
            when (text[at]) {
                '\\' -> at += 2
                '"' -> return at
                else -> at++
            }
        }
        return null
    }

    private fun decode(literal: String): String? = try {
        json.decodeFromString(String.serializer(), literal)
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
