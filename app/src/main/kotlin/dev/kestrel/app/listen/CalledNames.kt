package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.Requests
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.voice.SpokenName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/**
 * The name that the owner gave Kestrel beside "Kestrel" (design spec, section 8.3), stored encrypted like every setting:
 * [text] as he wrote it, or "" for none, what a lesson [learned] of how he says it, and whether it is also the name of a
 * [place].
 */
@Serializable
data class OwnName(val text: String = "", val learned: LearnedName = LearnedName(), val place: Boolean = false) {
    // What he calls Kestrel must not reach a log (design spec, section 13.5).
    override fun toString() = "OwnName(given=${text.isNotEmpty()}, $learned)"
}

/**
 * The names that Kestrel answers to (design spec, section 8.3): "Kestrel" always, and [own], the one that the owner gave it.
 * [kestrel] and [ofOwn] are what lessons learned of how he says each, and [place] says that [own] is also a place. This is the one place that knows the second name: the
 * keyword spotter hears both as Kestrel's name, and [read] and [typed] write "Kestrel" for it where it addresses Kestrel, so
 * that every rule after them knows "Kestrel" alone. Where it is a word of what he asks, it stays, also for the AI provider.
 */
data class CalledNames(
    val kestrel: NameKnowledge = NameKnowledge.Defaults,
    val own: String? = null,
    val ofOwn: NameKnowledge = NameKnowledge.Defaults,
    val place: Boolean = false,
) {
    /** The name that Kestrel shows as the one that it listens for. */
    val shown: String get() = own ?: KESTREL

    /** What Kestrel knows of how the owner says [shown], the name that a lesson teaches. */
    val taught: NameKnowledge get() = if (own == null) kestrel else ofOwn

    /** [own] as the rules compare it: folded, in small letters. */
    val ownKey: String? = own?.let(::nameKey)

    /** What the keyword spotter listens for as Kestrel's name. */
    val spoken: List<SpokenName> get() = listOfNotNull(kestrel.name.spoken, ownKey?.let { ofOwn.name.spoken.copy(own = it) })

    private val words: Set<String> get() = kestrel.name.words + ofOwn.name.words

    /** The transcript [text] with "Kestrel" for every name of Kestrel's; [spotted] and [stopSpotted] are as in [Requests.read]. */
    fun read(text: String, spotted: Boolean, stopSpotted: Boolean = false): String =
        Requests.withName(text, words, spotted, ownKey, stopSpotted)

    /** The typed [text] with "Kestrel" for the owner's own name for it where he calls Kestrel by it; [words] says where he typed. */
    fun typed(text: String, words: Requests.Words): String =
        read(text, spotted = false).let { if (it == text || Requests.addresses(text, it, spotted = false, stopSpotted = false, words)) it else text }

    // As OwnName.
    override fun toString() = "CalledNames(own=${own != null})"

    companion object {
        const val KESTREL = BoostWordSource.NAME

        /** The stored settings while the speech models are [models]. */
        fun of(learned: LearnedName, own: OwnName, models: String) = CalledNames(
            NameKnowledge.of(learned, models),
            own.text.takeIf { it.isNotEmpty() },
            NameKnowledge.of(own.learned, models),
            own.place,
        )

        /** [text] as the rules compare a name. */
        fun nameKey(text: String): String = Normalizer.normalize(text)
    }
}

/** The names that count now, or "Kestrel" alone after a read that failed, which [report] gets, so that Kestrel starts all the same. */
internal suspend fun Flow<CalledNames>.current(report: (String, Throwable) -> Unit): CalledNames = try {
    first()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    report("Reading Kestrel's names", e)
    CalledNames()
}
