package dev.kestrel.app.debug

import dev.kestrel.app.debug.TestHooks.HookError

/**
 * An extra of a hook whose value is one of a fixed set of [words], each of which stands for one [T]: the one place that
 * names the words, so that the hook's dispatch, which takes a [T], and the error that it answers for any other value,
 * which the device tests compare as [missing], never differ.
 */
internal class HookChoice<T>(private val extra: String, private val words: Map<String, T>) {
    init {
        require(words.isNotEmpty()) { "a choice needs words" }
    }

    /** The error's text for a value that is missing or none of the words: "add --es do with one of a, b or c". */
    val missing: String = "add --es $extra with one of ${listed(words.keys.toList())}"

    /** The [T] whose word [value] is; any other value is a [HookError] with [missing]. */
    fun of(value: String?): T = words[value] ?: throw HookError(missing)

    private companion object {
        fun listed(words: List<String>): String =
            if (words.size == 1) words.single() else words.dropLast(1).joinToString() + " or " + words.last()
    }
}
