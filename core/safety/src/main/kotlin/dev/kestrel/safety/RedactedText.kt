package dev.kestrel.safety

/**
 * A text of [Redactor.placed]: the [source] with its [secrets], ranges in their order and apart, each with its
 * placeholder. Its positions are the source's, so they stay the same when a later redaction of the same text knows more.
 */
class RedactedText internal constructor(private val source: String, private val secrets: List<Pair<IntRange, String>>) {
    val length: Int get() = source.length

    /** The characters from [from] to before [to], redacted: a secret that lies across an end gives its whole placeholder. */
    fun part(from: Int, to: Int): String {
        val out = StringBuilder()
        var at = from
        for ((range, placeholder) in secrets) {
            if (range.last < from) continue
            if (range.first >= to) break
            out.append(source, at, maxOf(at, range.first)).append(placeholder)
            at = range.last + 1
        }
        return out.append(source, minOf(at, to), to).toString()
    }

    /** [at], or the end of the secret that lies across it. */
    fun after(at: Int): Int = secrets.firstOrNull { at > it.first.first && at in it.first }?.let { it.first.last + 1 } ?: at

    override fun toString(): String = "RedactedText(length=$length, secrets=${secrets.size})"
}
