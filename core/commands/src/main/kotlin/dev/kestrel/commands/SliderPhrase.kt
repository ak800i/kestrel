package dev.kestrel.commands

import dev.kestrel.commands.text.Normalizer

/**
 * A slider's name and a level at the end of a phrase: "set Contrast to 50 percent", "Contrast max", "turn Contrast all
 * the way up". With a verb and a level that is no bare number, it is a [Command.SetSlider]. Any other such phrase may be a
 * label or speech ("HBO Max", "set the alarm to 7"), so it stays [Command.Bare], and the executor moves a slider only when
 * one on the screen clearly has that name.
 */
object SliderPhrase {
    private val SET_VERBS = setOf("set", "put", "turn")

    // After these, "50 percent" without "to" is an amount.
    private val CHANGE_VERBS = setOf("increase", "increment", "raise", "decrease", "decrement", "lower", "reduce")
    private val ENDS = mapOf("up" to 100, "down" to 0)

    // Words that alone name no slider. "Volume" and "brightness" alone are the phone's, whose phrases [GrammarPhone] reads.
    private val NO_NAMES = setOf("the", "my", "a", "it", "this", "that", "them", "to", "at", "on", "up", "down", "all", "way", "volume", "brightness")

    /** The slider and the level that the bare speech [text] names, or null. */
    fun read(text: String): Command.SetSlider? = find(Normalizer.words(text), text)?.first?.takeIf { it.percent <= 100 }

    internal fun command(words: List<String>, text: String): Command.SetSlider? = find(words, text)?.takeIf { it.second }?.first

    // The phrase, and whether it is a command whatever the screen shows.
    private fun find(all: List<String>, text: String): Pair<Command.SetSlider, Boolean>? {
        val words = all.subList(0, CommandParser.politeEnd(all, 0, all.size, keep = 0))
        val changes = words.firstOrNull() in CHANGE_VERBS
        val verb = changes || words.firstOrNull() in SET_VERBS
        val from = if (verb) 1 else 0
        val way = words.size - SpokenLevel.ALL_THE_WAY.size - 1
        if (way > from && words.subList(way, words.size - 1) == SpokenLevel.ALL_THE_WAY) {
            return ENDS[words.last()]?.let { slider(words, text, from, way, verb, it) }?.to(verb)
        }
        for (start in from + 1 until words.size) {
            val level = SpokenLevel.at(words, start)?.takeIf { it.end == words.size } ?: continue
            if (words[start - 1] == "by" || (changes && !level.placed)) return null
            // "Turn Contrast up to 50 percent".
            val end = if (level.placed && start - 1 > from && words[start - 1] in ENDS) start - 1 else start
            val clear = verb && (!level.number || level.unit || '%' in text)
            return slider(words, text, from, end, verb, level.percent)?.to(clear)
        }
        return null
    }

    private fun slider(words: List<String>, text: String, from: Int, end: Int, verb: Boolean, percent: Int): Command.SetSlider? {
        if (words.subList(from, end).all { it in NO_NAMES }) return null
        val target = TargetWords.read(words, text, from, end)?.takeIf { verb || it is Target.Label } ?: return null
        return Command.SetSlider(target, percent)
    }
}
