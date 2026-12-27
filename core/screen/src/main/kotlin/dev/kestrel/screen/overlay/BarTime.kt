package dev.kestrel.screen.overlay

/**
 * How long the feedback bar shows a text before it fades (design spec, section 8.9): longer for a longer text, so that an
 * answer can be read, and never longer than [LONGEST_MILLIS].
 */
object BarTime {
    const val LONGEST_MILLIS = 15_000L
    private const val SHORTEST_MILLIS = 4_000L
    private const val PER_CHARACTER_MILLIS = 50L

    fun millis(text: String): Long = (SHORTEST_MILLIS + PER_CHARACTER_MILLIS * text.length).coerceAtMost(LONGEST_MILLIS)
}
