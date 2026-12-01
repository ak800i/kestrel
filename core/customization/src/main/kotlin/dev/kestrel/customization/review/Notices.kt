package dev.kestrel.customization.review

import dev.kestrel.agent.OwnerLines
import dev.kestrel.commands.text.Normalizer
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

    /** Escaped characters, such as `\u0041`, in the front matter's values. */
    data class Escapes(val count: Int) : Notice

    /** Datamarking's marks (`ˆ`), which only Kestrel writes, in screen text. */
    data class Datamarks(val count: Int) : Notice
}

/**
 * What the review shows above a file's text (spec 22.3.4): the write gate's result first, then each thing that it finds,
 * only when it finds it: web addresses, phone numbers, e-mail addresses, the words of section 12.2 (send, call, delete,
 * pay, install and their Serbian forms), lines that start like Kestrel's owner lines, escaped characters in values, and
 * datamarking's marks. Skills' files and `allowed-tools` (8F) and keys that another memory file defines (8E) join it with
 * their domains.
 */
object Notices {
    private val LINK = Regex("""https?://\S+|\bwww\.\S+""", RegexOption.IGNORE_CASE)
    private val PHONE = Regex("""\+?\d[\d \-()]{5,}\d""")
    private val MAIL = Regex("""[^\s@"]+@[^\s@"]+\.[^\s@"]+""")
    private val ESCAPE = Regex("""\\(u[0-9A-Fa-f]{4}|U[0-9A-Fa-f]{8}|x[0-9A-Fa-f]{2})""")

    /** The words of section 12.2 in their folded forms, English and Serbian. */
    val ACTION_WORDS: Set<String> = setOf(
        "send", "sends", "sending", "sent", "posalji", "posaljite", "salji", "poslati",
        "call", "calls", "calling", "pozovi", "pozovite", "zovi", "nazovi", "pozvati",
        "delete", "deletes", "deleting", "obrisi", "obrisite", "izbrisi", "brisi", "obrisati",
        "pay", "pays", "paying", "plati", "platite", "platiti",
        "install", "installs", "installing", "instaliraj", "instalirajte", "instalirati",
    )

    fun of(text: String, gate: GateResult): List<Notice> = listOfNotNull(
        Notice.Gate(gate),
        count(LINK, text)?.let(Notice::Links),
        // An e-mail address's digits are no phone number, and a link's neither.
        count(PHONE, LINK.replace(MAIL.replace(text, " "), " "))?.let(Notice::Phones),
        count(MAIL, text)?.let(Notice::Mail),
        Normalizer.words(text).filter { it in ACTION_WORDS }.distinct().takeIf { it.isNotEmpty() }?.let(Notice::ActionWords),
        text.lines().count { line -> OwnerLines.MARKERS.any { line.trimStart().startsWith(it) } }.takeIf { it > 0 }?.let(Notice::OwnerLines),
        count(ESCAPE, text)?.let(Notice::Escapes),
        text.count { it == Normalizer.DATAMARK }.takeIf { it > 0 }?.let(Notice::Datamarks),
    )

    private fun count(pattern: Regex, text: String): Int? = pattern.findAll(text).count().takeIf { it > 0 }
}
