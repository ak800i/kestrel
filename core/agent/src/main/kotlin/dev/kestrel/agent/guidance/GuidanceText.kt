package dev.kestrel.agent.guidance

import dev.kestrel.agent.loop.Redacted
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Redactor

/**
 * The budgets of the guidance in tokens (spec 22.5.1), counted as section 11.3 counts ([GuidanceText.tokens]): the
 * standing block's instructions, the memory's notes and the index, the scoped guidance of a run's start, the guidance at
 * one point and in one run, a loaded file, a search, and the texts that one run holds loaded.
 */
data class GuidanceBudgets(
    val instructions: Int,
    /** The memory's notes in the standing block (spec 22.5.1; plan 8E). */
    val notes: Int,
    val index: Int,
    val scoped: Int,
    val point: Int,
    val run: Int,
    val skill: Int,
    val file: Int,
    val search: Int,
    val loaded: Int,
) {
    private fun capped(cap: Int) = GuidanceBudgets(
        minOf(instructions, cap), minOf(notes, cap), minOf(index, cap), minOf(scoped, cap), minOf(point, cap), minOf(run, cap),
        minOf(skill, cap), minOf(file, cap), minOf(search, cap), minOf(loaded, cap),
    )

    companion object {
        val DEFAULT = GuidanceBudgets(
            instructions = 1_500, notes = 500, index = 1_000, scoped = 1_500, point = 800, run = 3_000,
            skill = 5_000, file = 3_000, search = 600, loaded = 12_000,
        )

        /**
         * [DEFAULT], or for a local Ollama model each budget at most its share of the window ([ModelInfo.localShare]), the
         * rule that the records block's budget takes too.
         */
        fun of(model: ModelInfo): GuidanceBudgets = model.localShare?.let(DEFAULT::capped) ?: DEFAULT
    }
}

/**
 * The one rule of how an approved file reads in a request (spec 22.5.4): under Kestrel's own header, with every line of
 * the file indented by two spaces, so that no line of a file can start one of Kestrel's own lines or an owner's line; and
 * the one count of its tokens, which the run's budgets and the review's "does it fit" both use.
 */
object GuidanceText {
    private const val INDENT = "  "

    /** The first line of the index (spec 22.6.2), which the system prompt names. */
    const val INDEX_HEADER = "Instructions and skills that the skill tool loads by name:"

    /** The description in the index of an always-on file that a small budget left out (spec 22.5.1). */
    const val LEFT_OUT_DESCRIPTION = "always-on instructions that did not fit; load them with skill"

    /** A description in the index is cut at this many characters (spec 22.6.2). */
    const val DESCRIPTION_LIMIT = 300

    /** The last line of a file that a load cut at its budget (spec 22.6.2). */
    const val CUT_LINE = "(Kestrel cut this file to fit; the rest was left out.)"

    /**
     * Kestrel's line in place of the owner's words when he started a skill with its `/` and typed no task after its name
     * (spec 22.6.3; plan 8F, fix 93): the skill's name is its author's words, never his, so the context's started skill
     * alone says what to do.
     */
    const val STARTED_ALONE = "The owner started the skill in the context with its / and typed no task; do what that skill says."

    /**
     * Kestrel's line when the owner typed `/` and [name] but the command's pin holds no skill of that name that he may
     * start (spec 22.6.3; plan 8F, fix 93): the name is data, never his words, and starts nothing.
     */
    fun notStarted(name: String): String = "The owner typed / and the name ${ScreenText.quoteWhole(name)}, which is no skill that he can start."

    /** The words that start the gate's result, by which the scripted model knows that the gate held its call. */
    const val NOT_YET = "Not run yet: first read the owner's instructions for "

    /** The first line of the gate's result before a kind's first call (spec 22.5.3). */
    fun notYet(kind: TaskScope): String = "$NOT_YET${kind.wire}."

    /** The line that names the files that a part's budget left out, which skill loads by name (spec 22.5.1). */
    fun leftOut(names: List<String>): String = "Left out to fit: ${names.joinToString(", ")}. Load them with skill by name if the task needs them."

    /**
     * The line that names the memory files that a part's budget left out, the standing block's notes or a scoped file at its
     * point, which `memory` recalls and `skill` never loads (plan 8E).
     */
    fun leftOutMemory(names: List<String>): String = "Memory files left out to fit: ${names.joinToString(", ")}. Recall them with memory if the task needs them."

    /** The header of a file of [kind] (spec 22.5.4), which the system prompt names. */
    fun header(path: String, kind: GuidanceKind = GuidanceKind.INSTRUCTIONS): String = when (kind) {
        GuidanceKind.INSTRUCTIONS -> "The owner's instructions ($path):"
        GuidanceKind.MEMORY -> "The owner's memory ($path):"
    }

    /**
     * [text] under [path]'s header of [kind], each line indented; its lines are those of the one line rule
     * ([Normalizer.lines]: LF, CR, CR LF, U+2028 and U+2029), each ended by LF, so that no line of the file is read as one
     * of Kestrel's own (spec 22.5.4), and trailing lines that are blank or hold only spaces go, so that a body with nothing
     * in it (a file of front matter alone) is its header alone.
     */
    fun file(path: String, text: String, kind: GuidanceKind = GuidanceKind.INSTRUCTIONS): String = under(header(path, kind), text)

    /** [text] under Kestrel's own [header], each line indented, by the one rule of the owner's texts in a prompt (spec 22.5.4), as [file] has it. */
    fun under(header: String, text: String): String =
        (listOf(header) + Normalizer.lines(text).dropLastWhile { it.isBlank() }.map { INDENT + it }).joinToString("\n")

    /**
     * The header of a skill's `SKILL.md` at [path] (spec 22.6.2; plan 8F), which names the skill and its [version] when it
     * has one, on one line, and which the system prompt names.
     */
    fun skillHeader(name: String, version: String?, path: String): String =
        "The owner's skill $name" + (version?.let { ", version " + Normalizer.lines(it).joinToString(" ") } ?: "") + " ($path):"

    /** The header of a file at [path] that a skill's `SKILL.md` links to (spec 22.6.2; plan 8F), which the system prompt names. */
    fun skillFileHeader(path: String): String = "The owner's skill file ($path):"

    /**
     * A loaded text of the owner's as one bounded text (spec 22.6.2; plan 8F, change to the design 19): [body] under
     * [header], indented by the one rule ([under]), the line that says that it was cut ([CUT_LINE]) when the body did not
     * fit, and the line of the files that it [links] to. Together they stay within [budget] tokens. The links' line takes at
     * most a fifth of the budget, cut at whole paths and ended with "and N more" when some are left out; the body takes what
     * is left. Each part is redacted once by [redactor], the run's, the body whole before it is cut, so that no part of a
     * secret across the cut is left readable; the links' layout is chosen by a trial with a copy of its vault, so that the
     * paths that the line leaves out never reach it.
     */
    fun skillText(header: String, body: String, links: List<String>, budget: Int, redactor: Redactor): Redacted {
        val text = under(header, body)
        val whole = redactor.redact(text)
        val line = if (links.isEmpty()) null else redactor.redact(linksLine(links, shownLinks(links, budget / LINKS_SHARE, redactor)))
        fun joined(body: String) = listOfNotNull(body, line).joinToString("\n")
        if (tokens(joined(whole)) <= budget) return Redacted.kestrel(joined(whole))
        var low = 0
        var high = whole.length
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (tokens(joined(cut(whole, mid))) <= budget) low = mid else high = mid - 1
        }
        return Redacted.kestrel(joined(cut(whole, low)))
    }

    // How many of [links] the links' line shows within [budget]: all of them, else the most whole paths, each layout
    // measured by a trial with a copy of [redactor]'s vault, so that a path that the line leaves out never reaches it. Below
    // all of them, a line grows with each path that it shows, so the most that fit are found by halving.
    private fun shownLinks(links: List<String>, budget: Int, redactor: Redactor): Int {
        fun fits(count: Int) = tokens(Redactor(redactor.vault.copy()).redact(linksLine(links, count))) <= budget
        if (fits(links.size)) return links.size
        var low = 0
        var high = links.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (fits(mid)) low = mid else high = mid - 1
        }
        return low
    }

    // The line of a skill's [links], the first [count] of them by path and how many more there are.
    private fun linksLine(links: List<String>, count: Int): String {
        val left = links.size - count
        val items = links.take(count) + listOfNotNull("and $left more".takeIf { left > 0 })
        return "Files that this skill links to; load one with skill, its name and the file: ${items.joinToString(", ")}."
    }

    // [text]'s first [length] characters, never inside a surrogate pair, and the line that says that it was cut.
    private fun cut(text: String, length: Int): String {
        val end = if (length > 0 && length < text.length && text[length - 1].isHighSurrogate()) length - 1 else length
        return text.substring(0, end).trimEnd() + "\n" + CUT_LINE
    }

    // The links' line takes at most this share of a skill's budget (plan 8F, change to the design 19).
    private const val LINKS_SHARE = 5

    /** The header of a `memory` recall's matches (spec 22.5.5), which the system prompt's "The owner's memory" names. */
    const val RECALL_HEADER = "The owner's memory, the entries that match:"

    fun tokens(text: String): Int = ScreenText.tokens(text)

    /**
     * A file as it enters a run (spec 22.5.4): under its header, redacted once by [redactor], the run's, as the redact-once
     * type that no one redacts again.
     */
    fun entering(path: String, text: String, redactor: Redactor, kind: GuidanceKind = GuidanceKind.INSTRUCTIONS): Redacted =
        Redacted.of(redactor, file(path, text, kind))

    /**
     * Whether always-on files of (path, decoded text) [files] fit the standing block's budget for instructions together
     * (spec 22.5.1), each counted as it would enter: [entering] with [redactor], the same rule and redactor class as the
     * run's, so that its placeholders are the run's and a file that the review lets in is never left out of the block for a
     * secret's placeholder.
     */
    fun alwaysOnFits(files: List<Pair<String, String>>, redactor: Redactor): Boolean =
        files.sumOf { (path, text) -> tokens(entering(path, text, redactor).text) } <= GuidanceBudgets.DEFAULT.instructions
}
