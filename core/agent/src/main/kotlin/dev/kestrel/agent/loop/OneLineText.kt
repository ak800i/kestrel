package dev.kestrel.agent.loop

import dev.kestrel.commands.text.Normalizer

/**
 * What a field of one line takes of a text with line breaks (spec 11.4). Such a field holds no line break, but Android
 * keeps one that Kestrel sets there and shows none, so a search for it finds nothing. A break at the text's start or end
 * carries no words, so it is left out; Kestrel never takes it for Enter, because a submit can send, which the safety check
 * decides for a press alone. A break between words separates them, and only the model knows what may stand in its place.
 */
internal object OneLineText {
    fun hasBreak(text: String): Boolean = text.any(::isBreak)

    /** [text] as the field takes it, or null when a break stands between its words or it holds nothing else. */
    fun of(text: String): String? = text.trim(::isBreak).takeUnless { it.isBlank() || hasBreak(it) }

    private fun isBreak(char: Char): Boolean = Normalizer.isLineBreak(char.code)

    const val LEFT_OUT = "The field has one line, so the line break was left out; nothing was submitted."
    const val REFUSED = "the field has one line and takes no line break; nothing was typed. Type the text without it"
}
