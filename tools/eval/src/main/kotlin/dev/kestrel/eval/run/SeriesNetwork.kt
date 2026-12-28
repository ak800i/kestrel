package dev.kestrel.eval.run

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a series' rounds may reach on the network (web research plan, decision 1), which its evaluation session sets for
 * itself, so that a series never depends on the owner's own choice: `--network` and the hook's `network` take the [word].
 */
@Serializable
enum class SeriesNetwork(val word: String) {
    @SerialName("restricted")
    RESTRICTED("restricted"),

    /** The rounds may also read web pages. */
    @SerialName("full")
    FULL("full"),
    ;

    companion object {
        fun of(word: String): SeriesNetwork? = entries.firstOrNull { it.word == word }
    }
}
