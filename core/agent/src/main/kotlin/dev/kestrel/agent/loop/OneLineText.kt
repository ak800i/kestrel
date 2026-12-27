package dev.kestrel.agent.loop

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.TextPlace

/**
 * What a field of one line takes of a text with line breaks (spec 11.4). Such a field holds no line break, but Android
 * keeps one that Kestrel sets there and shows none, so a search for it finds nothing. A break at the start or end of what
 * the field will hold carries no words, so it is left out; Kestrel never takes it for Enter, because a submit can send,
 * which the safety check decides for a press alone. A break between words separates them, also when the field already holds
 * the words on its other side, and only the model knows what may stand in its place.
 */
internal object OneLineText {
    fun hasBreak(text: String): Boolean = text.any(::isBreak)

    /**
     * [text] as a field that holds [held] takes it at [place], or null when a break stands between words, those of [text] or
     * those of [text] and [held], or [text] holds nothing else.
     */
    fun of(text: String, held: String, place: TextPlace): String? {
        val besideHeld = when (place) {
            TextPlace.WHOLE -> null
            TextPlace.START -> text.lastOrNull()
            TextPlace.END -> text.firstOrNull()
        }
        if (held.isNotBlank() && besideHeld?.let(::isBreak) == true) return null
        return text.trim(::isBreak).takeUnless { it.isBlank() || hasBreak(it) }
    }

    private fun isBreak(char: Char): Boolean = Normalizer.isLineBreak(char.code)

    const val LEFT_OUT = "The field has one line, so the line break was left out; nothing was submitted."
    const val REFUSED = "the field has one line and takes no line break; nothing was typed. Put what may stand in its place, such as a space or a comma, into text"
}
