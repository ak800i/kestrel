package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.NameSound
import dev.kestrel.app.orchestrator.NameSound.Learnable
import dev.kestrel.app.orchestrator.Requests
import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.NameEar
import dev.kestrel.voice.SpokenName
import dev.kestrel.voice.Utterance

/** One thing that the owner said for the page "Teach Kestrel your voice", with what the recogniser wrote for it. */
internal class NameTry(val speech: Utterance, val transcript: String)

/**
 * How a lesson ended: the [name] that counts from now on, how many of the tries Kestrel heard [before] and [after], and the
 * ordinary words that the recogniser wrote for the name ([ordinary]), such as "castle", which Kestrel does not learn.
 * [falseAlarms]: how many of his sentences without the name Kestrel still takes for its name.
 */
data class NameResult(
    val name: LearnedName,
    val before: NameCounts,
    val after: NameCounts,
    val ordinary: List<String>,
    val falseAlarms: Int,
) {
    // The words are the owner's (design spec, section 13.5).
    override fun toString() = "NameResult(before=$before, after=$after, ${ordinary.size} ordinary words, falseAlarms=$falseAlarms)"
}

/**
 * Finds what makes Kestrel hear its owner say one of its names, [name] (design spec, section 8.3), on the phone and from his
 * tries alone:
 *
 * 1. Spellings for the keyword spotter: what its own model writes for each try, when it sounds like the name. A spelling
 *    stays only when it makes the spotter hear a try that it missed, and none of his sentences without the name.
 * 2. The most careful tuning: Kestrel's own, unless a more eager one hears more tries and still none of those sentences.
 * 3. The words that the recogniser writes for the name in at least [ENOUGH] tries, unless one is an ordinary word or makes one
 *    of those sentences start with the name. They count only together with the spotter's hit (`Requests.withName`).
 */
internal class NameLearner(private val ear: NameEar, private val name: TaughtName = TaughtName.KESTREL) {
    /**
     * Learns from [named], the tries with the name, and [others], the sentences without it. [active] is what counted until
     * now. It stays when the new lesson hears no more of the tries than it does.
     */
    fun learn(named: List<NameTry>, others: List<NameTry>, active: LearnedName, models: String): NameResult {
        val missed = named.filterNot { hears(it, SpokenName()) }
        val spellings = missed.mapNotNull { spelling(ear.pieces(it.speech)) }.distinct().filter { spelling ->
            val alone = SpokenName(listOf(spelling))
            missed.any { hears(it, alone) } && others.none { hears(it, alone) }
        }
        val spoken = tuned(SpokenName(spellings), named, others)
        val parts = named.map { it.transcript }.filterNot { startsWithName(it, emptySet(), spotted = false) }.map { namePart(Requests.nameWords(it)) }
        val words = parts.filter { name.sound.learnable(it) == Learnable.YES }.groupingBy { it.joinToString("") }.eachCount()
            .filterValues { it >= ENOUGH }.keys
            .filter { word -> others.none { startsWithName(it.transcript, setOf(word), spotted = true) } }
            .toSet()
        val taught = LearnedName(models, spoken.spellings, spoken.tuning?.boost, spoken.tuning?.threshold, words)
        val before = count(named, active)
        val after = count(named, taught)
        val better = after.listening + after.paused > before.listening + before.paused
        val kept = if (better || active.models != models) taught else active
        val counts = if (kept === taught) after else before
        return NameResult(
            name = kept.copy(before = before, after = counts),
            before = before,
            after = counts,
            ordinary = parts.filter { name.sound.learnable(it) == Learnable.ORDINARY }.map { it.joinToString(" ") }.distinct(),
            falseAlarms = count(others, kept).listening,
        )
    }

    // A more eager tuning hears more, also what is no name, so it must earn its place with the owner's own tries.
    private fun tuned(spoken: SpokenName, named: List<NameTry>, others: List<NameTry>): SpokenName {
        var best = spoken
        var heard = named.count { hears(it, best) }
        for (tuning in EAGERER) {
            if (heard == named.size) break
            val next = spoken.copy(tuning = tuning)
            val hits = named.count { hears(it, next) }
            if (hits > heard && others.none { hears(it, next) }) {
                best = next
                heard = hits
            }
        }
        return best
    }

    private fun count(tries: List<NameTry>, learned: LearnedName): NameCounts {
        val heard = tries.map { hearing(it, learned) }
        return NameCounts(tries.size, heard.count { it.heard }, heard.count { it.heard && it.spotted })
    }

    /** What Kestrel makes of [tried] with what it [learned]. */
    fun hearing(tried: NameTry, learned: LearnedName): NameHearing {
        val spotted = hears(tried, learned.spoken)
        return NameHearing(spotted, startsWithName(tried.transcript, learned.words, spotted))
    }

    private fun hears(tried: NameTry, spoken: SpokenName): Boolean = ear.hearsName(tried.speech, spoken.copy(own = name.own))

    private fun startsWithName(transcript: String, learned: Set<String>, spotted: Boolean): Boolean =
        Requests.startsWithName(Requests.withName(transcript, learned, spotted, name.own), spotted)

    /** The spelling of the name in [pieces], or null when no word at their start may be learned. */
    fun spelling(pieces: List<String>): String? {
        val words = mutableListOf<MutableList<String>>()
        for (piece in pieces) {
            if (piece.startsWith(WORD_START) || words.isEmpty()) words += mutableListOf<String>()
            words.last() += piece
        }
        val texts = words.map { it.joinToString("").replace(WORD_START.toString(), "").lowercase() }
        // The model may write a word for the sound before the name, such as "and", also where he said none.
        return (0..minOf(1, texts.lastIndex)).map { first -> first to nearest(texts.drop(first)) }
            .filter { (_, part) -> name.sound.learnable(part) == Learnable.YES && name.sound.distance(part.joinToString("")) <= SPELLING_DISTANCE }
            .minByOrNull { (_, part) -> name.sound.distance(part.joinToString("")) }
            ?.let { (first, part) -> words.subList(first, first + part.size).flatten().joinToString(" ") }
    }

    /**
     * The words of [said] that stand where the name stands, one or two of them: what may be learned and sounds most like
     * the name, or else what sounds most like it. A word such as "hey" before the name is not part of it.
     */
    fun namePart(said: List<String>): List<String> =
        nearest(if (said.size > 1 && Requests.comesBeforeName(said.first())) said.drop(1) else said)

    private fun nearest(words: List<String>): List<String> = (1..minOf(2, words.size)).map { words.take(it) }
        .minWithOrNull(compareBy({ name.sound.learnable(it).ordinal }, { name.sound.distance(it.joinToString("")) }))
        .orEmpty()

    companion object {
        /**
         * The tunings after Kestrel's own, from careful to eager. The next one, 4 and 0.04, took five to seven phrases in two
         * hours of read speech for the name, and these none or one.
         */
        val EAGERER = listOf(KeywordTuning(2.5f, 0.1f), KeywordTuning(3f, 0.07f))

        // Spellings two sounds away, such as "kissal", fired on ordinary speech in the same two hours, and nearer ones never.
        private const val SPELLING_DISTANCE = 1

        // The recogniser may write anything once, so a word needs to come back before it is his.
        const val ENOUGH = 3

        private const val WORD_START = '▁'
    }
}

/**
 * The name that a lesson teaches: "Kestrel", or [own], the owner's own name for it as [CalledNames.ownKey] gives it. [text] is
 * what the page asks him to say, and [sound] says which words may be learned for it.
 */
internal class TaughtName(val text: String, val own: String?, val sound: NameSound) {
    companion object {
        val KESTREL = TaughtName(CalledNames.KESTREL, own = null, NameSound.KESTREL)
    }
}

/** Whether the keyword spotter heard the name in a try, and whether Kestrel took the try for one with its name. */
internal data class NameHearing(val spotted: Boolean, val heard: Boolean)
