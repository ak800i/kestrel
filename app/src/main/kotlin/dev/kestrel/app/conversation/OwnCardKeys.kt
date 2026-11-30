package dev.kestrel.app.conversation

import java.util.concurrent.atomic.AtomicInteger

/**
 * The keys of Kestrel's own cards, which no question of the conversation numbers: a hand-over's (design 10.3 of
 * sub-project 7) and an "Ask Kestrel?" offer's (design spec, section 22.7.2). They are negative, so that they never meet a
 * question's number, and one counter gives them all, so that two never meet each other. Any thread may call it.
 */
internal object OwnCardKeys {
    private val last = AtomicInteger()

    fun next(): Int = -last.incrementAndGet()
}
