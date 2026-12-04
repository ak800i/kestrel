package dev.kestrel.customization.review

import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.memory.Routine
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.FrontMatterValues
import dev.kestrel.customization.format.RoutineText
import dev.kestrel.customization.format.SkillHead
import dev.kestrel.customization.format.SkillLinks
import dev.kestrel.customization.format.ValuesRead
import dev.kestrel.customization.gate.GateResult

/** What Kestrel noticed in a file to review (spec 22.3.4): shown above its text, never as a verdict. */
sealed interface Notice {
    data class Gate(val result: GateResult) : Notice

    data class Links(val count: Int) : Notice

    data class Phones(val count: Int) : Notice

    data class Mail(val count: Int) : Notice

    /** The words of section 12.2 that the file holds, folded, in the order in which it first names them. */
    data class ActionWords(val words: List<String>) : Notice

    /** Lines that start like Kestrel's owner lines (`OwnerLines.MARKERS`). */
    data class OwnerLines(val count: Int) : Notice

    /** Escapes in the front matter's double-quoted values that decode to a character which the source does not show. */
    data class Escapes(val count: Int) : Notice

    /** Datamarking's marks (`ˆ`), which only Kestrel writes, in screen text. */
    data class Datamarks(val count: Int) : Notice

    /** A skill's other files, by their paths in its folder (spec 22.3.4 and 22.6.1; plan 8F). toString prints only their count. */
    data class SkillFiles(val files: List<String>) : Notice {
        override fun toString(): String = "SkillFiles(${files.size})"
    }

    /** The tools that a skill's `allowed-tools` names, which Kestrel shows and ignores (D40; plan 8F). toString prints only their count. */
    data class AllowedTools(val tools: List<String>) : Notice {
        override fun toString(): String = "AllowedTools(${tools.size})"
    }

    /** A skill's version ([from], the approved one, null for none) changed to [to] (spec 22.6.5; plan 8F). toString prints only lengths. */
    data class Version(val from: String?, val to: String?) : Notice {
        override fun toString(): String = "Version(from=${from?.length}, to=${to?.length})"
    }

    /** A skill's folder holds scripts, which Kestrel keeps and never runs (D46; plan 8F). */
    data object Scripts : Notice

    /** A routine's steps in Kestrel's words ([RoutineText]; spec 22.6.4; plan 8F). toString prints only their count. */
    data class RoutineSteps(val steps: List<String>) : Notice {
        override fun toString(): String = "RoutineSteps(${steps.size})"
    }
}

/**
 * What the review shows above a file's text (spec 22.3.4): the write gate's result first, then each thing that it finds,
 * only when it finds it: web addresses, phone numbers, e-mail addresses, the words of section 12.2 (send, call, delete,
 * pay, install and their Serbian forms), lines that start like Kestrel's owner lines, escapes in the front matter's values,
 * and datamarking's marks. It reads the text as the model reads it, without its hidden characters ([Normalizer.visible],
 * the one rule of what reaches a prompt), so that one hidden character hides nothing from it; only the datamarks, which
 * are hidden characters themselves, are counted in the text as written. A skill's files, its `allowed-tools`, its version
 * and its scripts ([skill]) and a routine's steps ([routine]) join it for those candidates (plan 8F), and keys that
 * another memory file defines (8E) with their domain.
 */
object Notices {
    private val LINK = Regex("""https?://\S+|\bwww\.\S+""", RegexOption.IGNORE_CASE)
    private val MAIL = Regex("""[^\s@"]+@[^\s@"]+\.[^\s@"]+""")
    private val DATE = Regex("""\b\d{4}-\d{1,2}-\d{1,2}\b|\b\d{1,2}[./-]\d{1,2}[./-]\d{2,4}\b""")
    private val NUMBER = Regex("""\+?\d[\d \-()]*\d""")

    // A phone number in its international form, after a "+", has at most 15 digits (E.164); in a national form, more
    // digits than a date and fewer than a card number.
    private val INTERNATIONAL_DIGITS = 8..15
    private val NATIONAL_DIGITS = 9..12

    /** The words of section 12.2 in their folded forms, English and Serbian. */
    val ACTION_WORDS: Set<String> = setOf(
        "send", "sends", "sending", "sent", "posalji", "posaljite", "salji", "poslati",
        "call", "calls", "calling", "pozovi", "pozovite", "zovi", "nazovi", "pozvati",
        "delete", "deletes", "deleting", "obrisi", "obrisite", "izbrisi", "brisi", "obrisati",
        "pay", "pays", "paying", "plati", "platite", "platiti",
        "install", "installs", "installing", "instaliraj", "instalirajte", "instalirati",
    )

    fun of(text: String, gate: GateResult): List<Notice> {
        val visible = Normalizer.visible(text)
        return listOfNotNull(
            Notice.Gate(gate),
            count(LINK, visible)?.let(Notice::Links),
            phones(visible).takeIf { it > 0 }?.let(Notice::Phones),
            count(MAIL, visible)?.let(Notice::Mail),
            Normalizer.words(visible).filter { it in ACTION_WORDS }.distinct().takeIf { it.isNotEmpty() }?.let(Notice::ActionWords),
            Normalizer.lines(visible).count { line -> OwnerLines.MARKERS.any { line.trimStart().startsWith(it) } }.takeIf { it > 0 }?.let(Notice::OwnerLines),
            ((FrontMatterValues.of(visible) as? ValuesRead.Values)?.escapes ?: 0).takeIf { it > 0 }?.let(Notice::Escapes),
            text.count { it == Normalizer.DATAMARK }.takeIf { it > 0 }?.let(Notice::Datamarks),
        )
    }

    /**
     * What the review notices of a skill's `SKILL.md` candidate besides [of]'s (spec 22.3.4, 22.6.1 and 22.6.5; D40, D46;
     * plan 8F): the folder's other [files] (paths in the folder), the tools that its `allowed-tools` names, which Kestrel
     * ignores, a change of its version against the approved [base] (null for a new skill), and that its scripts are kept
     * but never run; each only when it is there.
     */
    fun skill(head: SkillHead, base: SkillHead?, files: List<String>): List<Notice> = listOfNotNull(
        files.takeIf { it.isNotEmpty() }?.let(Notice::SkillFiles),
        head.allowedTools.takeIf { it.isNotEmpty() }?.let(Notice::AllowedTools),
        base?.takeIf { it.version != head.version }?.let { Notice.Version(it.version, head.version) },
        Notice.Scripts.takeIf { files.any(SkillLinks::script) },
    )

    /** What the review shows above a `routine.json` candidate's JSON (spec 22.6.4; plan 8F): its steps in Kestrel's words. */
    fun routine(routine: Routine): List<Notice> = listOf(Notice.RoutineSteps(RoutineText.steps(routine)))

    // The phone numbers of [text]: the digits of an e-mail address, a link or a date are none, and a run of digits counts
    // by how many it holds, so that a card number is none either.
    private fun phones(text: String): Int {
        val rest = DATE.replace(LINK.replace(MAIL.replace(text, " "), " "), " ")
        return NUMBER.findAll(rest).count { match ->
            val digits = match.value.count(Char::isDigit)
            if (match.value.startsWith("+")) digits in INTERNATIONAL_DIGITS else digits in NATIONAL_DIGITS
        }
    }

    private fun count(pattern: Regex, text: String): Int? = pattern.findAll(text).count().takeIf { it > 0 }
}
