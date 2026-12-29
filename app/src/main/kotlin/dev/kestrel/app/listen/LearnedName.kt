package dev.kestrel.app.listen

import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.SpokenName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/**
 * How many of the owner's [tries] at the name Kestrel heard: [listening], as while it listens, when the recogniser's words
 * may be enough, and [paused], as while it is paused, when the keyword spotter must hear the name too (design spec, section
 * 8.5).
 */
@Serializable
data class NameCounts(val tries: Int = 0, val listening: Int = 0, val paused: Int = 0)

/**
 * What Kestrel learned of how its owner says "Kestrel" (design spec, section 8.3), stored encrypted like every setting: the
 * [spellings] for the keyword spotter and their [boost] and [threshold], null for Kestrel's own; the [words] that the
 * recogniser writes for the name, in the form of `Requests.nameWords`; and how many tries it heard [before] and [after].
 * They hold only for the speech models that [models] names. The defaults mean that he has not taught Kestrel.
 */
@Serializable
data class LearnedName(
    val models: String = "",
    val spellings: List<String> = emptyList(),
    val boost: Float? = null,
    val threshold: Float? = null,
    val words: Set<String> = emptySet(),
    val before: NameCounts = NameCounts(),
    val after: NameCounts = NameCounts(),
) {
    /** What the keyword spotter needs of it. */
    val spoken: SpokenName
        get() = SpokenName(spellings, if (boost != null && threshold != null) KeywordTuning(boost, threshold) else null)

    // How the owner speaks must not reach a log (design spec, section 13.5).
    override fun toString() = "LearnedName(${spellings.size} spellings, ${words.size} words, before=$before, after=$after)"
}

/** What Kestrel knows of its owner's way to say its name, as the settings show it. */
sealed interface NameKnowledge {
    /** He has not taught Kestrel, or went back to the defaults. */
    data object Defaults : NameKnowledge

    data class Learned(val name: LearnedName) : NameKnowledge

    /** He taught Kestrel, but with other speech models, so it no longer counts. */
    data object ModelChanged : NameKnowledge

    companion object {
        /** What [stored] means while the speech models are [models]. */
        fun of(stored: LearnedName, models: String): NameKnowledge = when (stored.models) {
            "" -> Defaults
            models -> Learned(stored)
            else -> ModelChanged
        }
    }
}

/** What counts now: what Kestrel learned, or nothing beyond its defaults. */
val NameKnowledge.name: LearnedName get() = (this as? NameKnowledge.Learned)?.name ?: LearnedName()

/** What counts now, or the defaults after a read that failed, which [report] gets, so that Kestrel starts all the same. */
internal suspend fun Flow<NameKnowledge>.current(report: (String, Throwable) -> Unit): LearnedName = try {
    first().name
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    report("Reading how the owner says the name", e)
    LearnedName()
}
