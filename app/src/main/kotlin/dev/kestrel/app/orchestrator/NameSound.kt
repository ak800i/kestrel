package dev.kestrel.app.orchestrator

import java.text.Normalizer

/**
 * How a word that the recogniser wrote sounds next to one of Kestrel's names, [name] in small letters (design spec, section
 * 8.3). The recogniser spells a name that it does not expect in many ways, such as "Castrol", "Gastral" or "Que estrela", so
 * this compares sounds and not letters: k, c, g and q sound alike, and so do t and d, s and z, and all the vowels; h is silent,
 * and a doubled sound counts once. "Kestrel" is then `kastral`, and the distance between two words is how many sounds must be
 * added, removed or replaced. [ordinary] are the words that must never become the name, and [needs] is a sound without which
 * a word is too far away from it.
 */
class NameSound(name: String, private val ordinary: Set<String>, private val needs: Char? = null) {
    private val sound = of(name)

    /** Whether a word may be learned as the owner's way to say the name. */
    enum class Learnable {
        YES,

        /** An ordinary word near the name, such as "castle", which must not become the name. */
        ORDINARY,

        /** Not near the name. */
        OTHER,
    }

    /**
     * Whether the owner's own way to say the name may be [words], one or two words that the recogniser wrote for it. He said
     * the name, so one word may be two sounds away. Two words may be only one away, because pairs such as "guess the" are
     * ordinary speech, and never two ordinary words, such as "month and" for "Montana".
     */
    fun learnable(words: List<String>): Learnable {
        val joined = words.joinToString("")
        val limit = if (words.size == 1) 2 else 1
        return when {
            words.size !in 1..2 || !near(joined, limit) || (words.size == 2 && words.all { it in ordinary }) -> Learnable.OTHER
            joined in ordinary -> Learnable.ORDINARY
            else -> Learnable.YES
        }
    }

    /** How many sounds [word] is away from the name. */
    fun distance(word: String): Int = editDistance(of(word), sound)

    private fun near(word: String, limit: Int) = word.length >= SHORTEST && (needs == null || needs in of(word)) && distance(word) <= limit

    companion object {
        /** The same letters at the start of a word have one sound, longest first. */
        private val GROUPS = listOf("sch" to "s", "sh" to "s", "chr" to "kr", "ch" to "ts", "j" to "ts", "ck" to "k", "qu" to "k", "ph" to "f", "ß" to "s")
        private val MARKS = Regex("\\p{M}+")

        // A shorter word, such as "cast", is the start of too many others.
        private const val SHORTEST = 5

        /**
         * The words among English's 60,000 most used, in 2026, that sound at most two sounds away from the name, so that none of
         * them becomes the name by itself. The first line has those that are one sound away.
         */
        private val ORDINARY: Set<String> = """
            coastal gastric astral nostril nostrils mistrial costal mistral austral
            ancestral ashtray astray astro bestial boastful cassette casserole castaway caste caster castes casting castle castles castor casual causal
            caustic chaste chestnut coaster coasters contrast controls costa costly costume countries custard custer custodial custody custom customer cystic
            destroy destroyed destroyer destroys distal distill distress equestrian fastball fistful gastronomy gesture gestured gestures ghastly
            ghosted ghostly gospel gusto gusty hostel lustful lustre lustrous maestro menstrual minstrel mistress orchestral ostrich pastel pastoral
            pastries pastry pistol postal postural question questions restful restrain restroom rostrum scoundrel stroll vestal wistful crystal
        """.trim().split(Regex("\\s+")).toSet()

        /** "Kestrel" itself. */
        val KESTREL = NameSound("kestrel", ORDINARY, needs = 's')

        /**
         * Whether [word], one word or two written together, in small letters, is "Kestrel". The name's own sounds count always.
         * One sound away counts when the keyword spotter heard the name there ([spotted]), as with "Castro", or when the word is
         * written with a k, as no ordinary English word near the name is; two sounds away needs both. An ordinary word never counts.
         */
        fun isName(word: String, spotted: Boolean): Boolean =
            word !in ORDINARY && KESTREL.near(word, (if (spotted) 1 else 0) + (if (word.startsWith('k')) 1 else 0))

        private fun of(word: String): String {
            var letters = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")
            for ((group, sound) in GROUPS) letters = letters.replace(group, sound)
            return buildString {
                for (letter in letters) {
                    val sound = when (letter) {
                        'k', 'c', 'g', 'q' -> 'k'
                        's', 'z' -> 's'
                        't', 'd' -> 't'
                        'a', 'e', 'i', 'o', 'u', 'y' -> 'a'
                        'h' -> null
                        else -> letter
                    }
                    if (sound != null && sound != lastOrNull()) append(sound)
                }
            }
        }
    }
}

/** The Levenshtein distance: how many letters must be added, removed or replaced to turn [a] into [b]. */
internal fun editDistance(a: String, b: String): Int {
    var previous = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val current = IntArray(b.length + 1)
        current[0] = i + 1
        for (j in b.indices) {
            current[j + 1] = minOf(previous[j + 1] + 1, current[j] + 1, previous[j] + if (a[i] == b[j]) 0 else 1)
        }
        previous = current
    }
    return previous[b.length]
}
