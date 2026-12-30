package dev.kestrel.voice.sherpa

import dev.kestrel.voice.Keyword
import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.SpokenName
import java.util.Locale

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

    /**
     * The spellings of the names that Kestrel suggests, found and measured as those of "Kestrel" (design spec, section 8.2):
     * what the model writes for them in many voices, without what fired on read speech.
     */
    private val MEASURED: Map<String, List<String>> = mapOf(
        "montana" to listOf(
            "▁MO N T AN A", "▁MO N TA N A", "▁MO N T A N A", "▁MO N TH AN A", "▁MO N T AN AS", "▁MO N T AN N ER",
            "▁MO T AN A", "▁MA L T AN A",
        ),
        "mikado" to listOf(
            "▁MI K AD O", "▁MI K A D O", "▁MI CK AD O", "▁MI C ARD O", "▁MA C AD O", "▁MA C AR T O", "▁ N IC AD O",
            "▁ Y C AD O", "▁ M C C AD O",
        ),
        "columbo" to listOf(
            "▁COL UM B O", "▁COL U M B O", "▁CO LU M B O", "▁CO L UM B O", "▁C OL UM B O", "▁CO L U M B O", "▁COL UM B A",
            "▁COL UM B O S", "▁COL OM B O O", "▁COL ON B U", "▁A LU M B O", "▁PO LU M B O",
        ),
    )

    /** The other names that Kestrel suggests to its owner, best first. */
    val SUGGESTED: List<String> = MEASURED.keys.toList()

    /** A name of this many letters or fewer has few enough splits to list them all. */
    const val LONGEST_NAME = 12

    /** So many ways to split a name as a reader would; more of them only repeat the name in single letters. */
    const val MOST_SPLITS = 10
    private const val WORD_START = BoostWords.WORD_START.toString()

    private const val STOP = "▁ST O P"
    private const val CANCEL = "▁CAN CE L"

    /** The text of the spotter's keywords file: the lines of the keywords other than the name, with [tuning]. */
    fun others(tuning: KeywordTuning = KeywordTuning()): String = "$STOP ${suffix(tuning)} @stop\n$CANCEL ${suffix(tuning)} @cancel\n"

    /**
     * The lines of [names] as a stream of the spotter takes them, separated by "/": for each name the spellings that Kestrel
     * knows, or for a name that nobody measured its [splits], and the owner's, with the name's tuning or else [tuning]. A
     * spelling with a word piece outside [pieces], the model's, is left out, because it would end the process. The lines go to
     * sherpa-onnx in memory and never into a file, because the owner's name and spellings are stored encrypted (section
     * 13.4); sherpa-onnx searches them together with the file's.
     */
    fun names(names: List<SpokenName>, pieces: Set<String>, tuning: KeywordTuning = KeywordTuning()): String =
        names.flatMap { name ->
            val known = name.own?.let { MEASURED[it] ?: splits(it, pieces) } ?: KESTREL
            (known + name.spellings).distinct().filter { spelling -> spelling.split(' ').all { it in pieces } }
                .map { it to "$it ${suffix(name.tuning ?: tuning)} @kestrel" }
        }.distinctBy { it.first }.joinToString("/") { it.second }

    /**
     * The ways to write [name], letters from a to z, in the fewest of [pieces], the model's; none when they cannot spell it. At
     * most [MOST_SPLITS], and among ways of the same length first those that start with the longest piece.
     */
    fun splits(name: String, pieces: Set<String>): List<String> {
        val text = WORD_START + name.uppercase(Locale.ROOT)
        if (text.length > LONGEST_NAME + 1) return emptyList()
        val found = mutableListOf<List<String>>()
        fun from(start: Int, before: List<String>) {
            if (start == text.length) found += before
            for (end in start + 1..text.length) {
                val piece = text.substring(start, end)
                if (piece != WORD_START && piece in pieces) from(end, before + piece)
            }
        }
        from(0, emptyList())
        val longestFirst = Comparator<List<String>> { a, b -> a.indices.firstNotNullOfOrNull { (b[it].length - a[it].length).takeIf { it != 0 } } ?: 0 }
        return found.sortedWith(compareBy<List<String>> { it.size }.then(longestFirst)).take(MOST_SPLITS).map { it.joinToString(" ") }
    }

    private fun suffix(tuning: KeywordTuning) = ":${tuning.boost} #${tuning.threshold}"

    /** The keyword that a line's name stands for; null for an empty or unknown name. */
    fun keyword(name: String): Keyword? = when (name) {
        "kestrel" -> Keyword.KESTREL
        "stop" -> Keyword.STOP
        "cancel" -> Keyword.CANCEL
        else -> null
    }
}
