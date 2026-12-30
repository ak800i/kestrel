package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.NameSound
import dev.kestrel.app.orchestrator.Requests
import dev.kestrel.app.orchestrator.editDistance
import dev.kestrel.commands.Command
import dev.kestrel.commands.CommandHelp
import dev.kestrel.commands.CommandParser
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.voice.OwnNames

/** Why Kestrel does not take a name (design spec, section 8.3). */
enum class NameRefusal {
    /** It is no single word of letters. */
    NOT_ONE_WORD,

    /** Fewer than five letters or two syllables. */
    TOO_SHORT,
    TOO_LONG,

    /** It is "Kestrel", or sounds like it. */
    KESTREL,

    /** It is one of Kestrel's instant commands or its own phrases, or close to one. */
    COMMAND,

    /** An English word that people say every day. */
    ORDINARY_WORD,

    /** One of the owner's contacts. */
    CONTACT,

    /** The keyword model has no pieces for it. */
    NOT_SPELLABLE,

    /** Kestrel could not check or keep the name, as when a file cannot be read. */
    FAILED,
}

/**
 * Checks a name that the owner wants to give Kestrel before it counts (design spec, section 8.3). [ordinaryWords] reads the
 * words of [NameRefusal.ORDINARY_WORD], [placeNames] those of places, [contacts] the names of his contacts, or null while Kestrel may not read them, and
 * [spells] asks the keyword model.
 */
internal class NameCheck(
    private val ordinaryWords: suspend () -> Set<String>,
    private val placeNames: suspend () -> Set<String>,
    private val contacts: suspend () -> List<String>?,
    private val spells: suspend (String) -> Boolean,
) {
    /** Why Kestrel does not take [text] as its name, or null when it does. */
    suspend fun refusal(text: String): NameRefusal? {
        val name = CalledNames.nameKey(text)
        return when {
            name.isEmpty() || name.any { it !in 'a'..'z' } -> NameRefusal.NOT_ONE_WORD
            // Before its length, so that "stop" is refused for what it is.
            isCommand(name) -> NameRefusal.COMMAND
            name.length < SHORTEST || SYLLABLE.findAll(name).count() < 2 -> NameRefusal.TOO_SHORT
            name.length > OwnNames.LONGEST -> NameRefusal.TOO_LONG
            NameSound.isName(name, spotted = true) -> NameRefusal.KESTREL
            name in ordinaryWords() -> NameRefusal.ORDINARY_WORD
            contacts().orEmpty().any { name in Normalizer.words(it) } -> NameRefusal.CONTACT
            !spells(name) -> NameRefusal.NOT_SPELLABLE
            else -> null
        }
    }

    /** Whether [text] is also the name of a place, which Kestrel takes for its own name at the start of what he says. */
    suspend fun isPlace(text: String): Boolean = CalledNames.nameKey(text) in placeNames()

    private fun isCommand(name: String): Boolean =
        CommandParser.parse(name) !is Command.Bare || COMMAND_WORDS.any { editDistance(name, it) <= if (it.length > SHORT_COMMAND) 2 else 1 }

    companion object {
        /** The fewest letters of a name; a shorter one is too much like the start of other words. */
        const val SHORTEST = 5
        private const val SHORT_COMMAND = 4
        private val SYLLABLE = Regex("[aeiouy]+")

        private val COMMAND_WORDS: Set<String> by lazy {
            Requests.COMMAND_WORDS + CommandHelp.groups.flatMap { it.examples }.mapNotNull { Normalizer.words(it).firstOrNull() }
        }
    }
}
