package dev.kestrel.voice

import dev.kestrel.voice.sherpa.KeywordLines

/** What the keyword model allows of the name that the owner gives Kestrel beside "Kestrel" (design spec, section 8.2). */
object OwnNames {
    /** The names that Kestrel suggests, best first, in small letters: measured in many voices, with spellings of their own. */
    val SUGGESTED: List<String> get() = KeywordLines.SUGGESTED

    /** The most letters of a name. */
    const val LONGEST = KeywordLines.LONGEST_NAME
}
