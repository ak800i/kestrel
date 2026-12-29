package dev.kestrel.voice.sherpa

import dev.kestrel.voice.Keyword
import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.SpokenName

/**
 * The keyword spotter's keywords, written in the word pieces of its model, one keyword spelling to a line:
 * `<pieces> :<boost> #<threshold> @<name>` (design spec, section 8.2, B37). With a single spelling, the spotter never heard
 * "Kestrel" in tests, so it knows many: how a reader would split the word, and the pieces that the model itself writes when
 * it hears many voices say it, such as "castrol". It leaves out "hestrol", which more voices need, because the spotter then
 * takes "chest roll" for the name; the page "Teach Kestrel your voice" adds it for an owner who needs it. Every piece must be in the model's tokens.txt: with one unknown piece,
 * sherpa-onnx ends Kestrel's process (`_Exit`) while the spotter loads.
 */
internal object KeywordLines {
    private val KESTREL = listOf(
        "▁K EST RE L", "▁K ES T RE L", "▁K EST R EL", "▁K ES T R EL", "▁K E S T R E L",
        "▁K EST R A L", "▁K ES T R AL", "▁C EST RE L", "▁K EST R OL",
        "▁CA S T RO L", "▁CA S T RI L", "▁GU EST RI L", "▁GU EST R AL", "▁GU ES T RE L", "▁K ES TER AL", "▁K EST RA",
    )
    private const val STOP = "▁ST O P"
    private const val CANCEL = "▁CAN CE L"

    /**
     * The text of the spotter's keywords file, with [tuning]'s boost and threshold on every line; [name] adds the owner's
     * spellings of the name and may tune the name's lines.
     */
    fun text(tuning: KeywordTuning = KeywordTuning(), name: SpokenName = SpokenName()): String =
        name(tuning, name) + others(tuning)

    /** The lines of the keywords other than the name. */
    fun others(tuning: KeywordTuning = KeywordTuning()): String = "$STOP ${suffix(tuning)} @stop\n$CANCEL ${suffix(tuning)} @cancel\n"

    /** The lines of the name alone, with [spoken]'s tuning or else [tuning]. */
    fun name(tuning: KeywordTuning, spoken: SpokenName): String =
        (KESTREL + spoken.spellings).distinct().joinToString("") { "$it ${suffix(spoken.tuning ?: tuning)} @kestrel\n" }

    /** [name] without the spellings that have a word piece outside [pieces], the model's, which would end the process. */
    fun spellable(name: SpokenName, pieces: Set<String>): SpokenName =
        name.copy(spellings = name.spellings.filter { spelling -> spelling.split(' ').all { it in pieces } })

    private fun suffix(tuning: KeywordTuning) = ":${tuning.boost} #${tuning.threshold}"

    /** The keyword that a line's name stands for; null for an empty or unknown name. */
    fun keyword(name: String): Keyword? = when (name) {
        "kestrel" -> Keyword.KESTREL
        "stop" -> Keyword.STOP
        "cancel" -> Keyword.CANCEL
        else -> null
    }
}
