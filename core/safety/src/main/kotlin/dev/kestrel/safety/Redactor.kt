package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.commands.text.Plain

/**
 * The gaps of a secret (spec 12.6), each rule defined once here, in the text's plain form ([Normalizer.plain]: without
 * hidden characters, each mark with its character, a line break as "\n", every other separator of [Normalizer.isSpace]
 * as " " and every dash of [Normalizer.isDash] as "-"). The redactor and the questions' hiding of vault values find their
 * patterns there and replace what they find in the text itself, hidden characters and marks inside it included.
 *
 * - **An exact value** ([valuePattern]: a vault value, such as a known code, card, JMBG, IBAN or token, and a typed
 *   value) and an IBAN of a country whose length Kestrel knows ([Checksums.IBAN_LENGTHS]), which its length and checksum
 *   prove (its letters after the country code in capitals, or all in small letters), may be split anywhere by any run of gaps ([RUN_CHARS]: spaces, dashes and line breaks, blank lines and the
 *   spaces around them included): an exact or a checksummed match cannot become a false one with a wider gap.
 * - **A card** ([cardRuns]): in a maximal run of digit groups joined by runs of gaps ([CARD_GAP_CHARS], which add the
 *   dot, slash, brackets, middle dot and bullet), every window from a group's start to a group's end with 13 to 19 digits
 *   that pass the Luhn check is redacted, and overlapping windows are one card, so that no part of a card stays visible,
 *   in any grouping. A secret that a screen shows across several texts is found in the texts joined ([Redactor.screen]).
 * - **A code**, a short group found near a keyword, splits only at one space or dash ([CODE_GAP]), never a line break,
 *   and so does the rule that makes a code part of a longer number ([CODE_CHARS]), because the model reads a code alone
 *   on its line.
 */
internal object Gaps {
    /** The gaps of a code in the plain form: one space or dash, never a line break. */
    val CODE_CHARS: Set<Char> = setOf(' ', '-')

    /** A gap between a code's groups. */
    val CODE_GAP: String = CODE_CHARS.joinToString("", prefix = "[", postfix = "]")

    /** The gaps of an exact value, an IBAN and a card in the plain form: spaces, dashes and line breaks. */
    val RUN_CHARS: Set<Char> = setOf('\n') + CODE_CHARS

    /** A run of [RUN_CHARS] in a pattern. */
    val RUN: String = RUN_CHARS.joinToString("", prefix = "[", postfix = "]+")

    private const val SHORTEST_CARD = 13
    private const val LONGEST_CARD = 19

    /**
     * The gaps between a card's groups in the plain form: [RUN_CHARS], and the separators that a card is also printed or
     * read with: ".", "/", "(", ")", the middle dot "·" and the bullet "•", alone or mixed with the others.
     */
    val CARD_GAP_CHARS: Set<Char> = RUN_CHARS + setOf('.', '/', '(', ')', '\u00B7', '\u2022')

    /**
     * The card rule: in [plain] (a plain form, whose digits are ASCII), each maximal run of digit groups joined by runs of
     * [CARD_GAP_CHARS], and in it every window from a group's start to a group's end with 13 to 19 digits that pass the
     * Luhn check. It gives the union of those windows, merged where they overlap: a real card is such a window, so it is
     * always covered whole, while the run's other numbers, such as phone numbers or dates beside it, stay unless a window
     * that passes holds them too. It reads the text once, and each group at most once for every one of the groups that
     * start at most 19 digits before it, so its time grows linearly with the text.
     */
    fun cardRuns(plain: String): List<IntRange> {
        val cards = mutableListOf<IntRange>()
        var index = 0
        while (index < plain.length) {
            if (plain[index] !in '0'..'9') {
                index++
                continue
            }
            val groups = mutableListOf<IntRange>()
            var at = index
            while (true) {
                val start = at
                while (at < plain.length && plain[at] in '0'..'9') at++
                groups += start until at
                var next = at
                while (next < plain.length && plain[next] in CARD_GAP_CHARS) next++
                if (next == at || next >= plain.length || plain[next] !in '0'..'9') break
                at = next
            }
            cards += luhnWindows(plain, groups)
            index = at
        }
        return cards
    }

    // The union of the windows of [groups] with 13 to 19 digits that pass the Luhn check, merged where they overlap. The
    // windows come in the order of their first group, so one pass merges them.
    private fun luhnWindows(plain: String, groups: List<IntRange>): List<IntRange> {
        val merged = mutableListOf<IntRange>()
        val digits = StringBuilder(LONGEST_CARD)
        for (first in groups.indices) {
            digits.setLength(0)
            var end = -1
            for (last in first until groups.size) {
                val group = groups[last]
                if (digits.length + (group.last - group.first + 1) > LONGEST_CARD) break
                digits.append(plain, group.first, group.last + 1)
                if (digits.length >= SHORTEST_CARD && Checksums.luhn(digits.toString())) end = group.last
            }
            if (end < 0) continue
            val previous = merged.lastOrNull()
            if (previous != null && groups[first].first <= previous.last) {
                merged[merged.lastIndex] = previous.first..maxOf(previous.last, end)
            } else {
                merged += groups[first].first..end
            }
        }
        return merged
    }

    /**
     * The pattern that finds the exact [value] in a text's plain form, with or without a run of gaps ([RUN]) between any
     * two of its code points, and without letter case when [ignoreCase]: the value's own plain form without its gaps, read
     * by code point, so that a supplementary character, such as an emoji in a password, is never split into its halves.
     * With [digits], no digit may stand right before or after it. Null for a value without any other character.
     */
    fun valuePattern(value: String, digits: Boolean = false, ignoreCase: Boolean = true): Regex? {
        val points = Normalizer.plain(value).text.codePoints().filter { point -> RUN_CHARS.none { it.code == point } }.toArray()
        if (points.isEmpty()) return null
        val body = points.joinToString("(?:$RUN)?") { Regex.escape(String(Character.toChars(it))) }
        val pattern = if (digits) "(?<![0-9])$body(?![0-9])" else body
        return if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
    }

    /** [text] with each match of [pattern] in its plain form replaced by [with] of the text that the match covers. */
    fun replace(text: String, pattern: Regex, with: (String) -> String): String {
        val plain = Normalizer.plain(text)
        val ranges = pattern.findAll(plain.text).filter { !it.range.isEmpty() }.map { plain.source(it.range) }.toList()
        if (ranges.isEmpty()) return text
        val out = StringBuilder(text.length)
        var last = 0
        for (range in ranges) {
            out.append(text, last, range.first).append(with(text.substring(range)))
            last = range.last + 1
        }
        return out.append(text, last, text.length).toString()
    }
}

/**
 * Replaces secrets with typed placeholders in every text that goes into a request (design D17 of sub-project 5; spec
 * 12.6): one-time codes near a keyword (in the text or in a neighbouring text of the same window), card numbers that pass
 * the Luhn check, IBANs with a valid checksum, JMBG numbers and access tokens. Phone numbers and e-mail addresses stay.
 * Each text is redacted exactly once, when it enters the conversation, before it is quoted; a value that the [vault]
 * already holds is replaced wherever it appears later, with or without a keyword. A literal placeholder in untrusted
 * text becomes `(KIND_n)` first, so that only Kestrel's own placeholders reach the vault. It reads a text, and gives it
 * back, without its hidden characters ([Normalizer.visible]), which the model never sees, so that a zero-width space
 * between a card number's groups hides nothing; the quoting deletes them before it already (`Quoting.clean`). Its
 * patterns read the text's plain form ([Gaps]).
 *
 * A screen's texts go through one pass ([screen]): every rule reads them joined by line breaks in their reading order, as
 * the model reads the observation, so that a secret that several elements or OCR boxes split is found, and each match
 * maps back to the texts by its position ([Joined]). There is no second rule for a single text: [redact] is the pass
 * over one text.
 */
class Redactor(val vault: Vault) {
    // A secret's range in the plain form, its kind, and for a value of the vault, that value.
    private class Hit(val range: IntRange, val kind: SecretKind, val known: String? = null)

    /** [text] redacted, with [neighbours], the texts beside it on the screen or in the same data line, for the codes' keywords. */
    fun redact(text: String, neighbours: List<String> = emptyList()): String = pass(listOf(text), neighbours).texts.single()

    /**
     * A screen's [texts], in their reading order (elements and OCR lines alike), redacted in one pass (spec 12.6): a card,
     * a known value, an IBAN, a JMBG, a token or a code that the texts show, also across several of them, becomes one
     * placeholder in each text that shows a part of it. A code's keyword counts in its own text within 40 characters, or
     * anywhere in the text before or after it.
     */
    fun screen(texts: List<String>): ScreenRedaction = pass(texts, emptyList())

    private fun pass(texts: List<String>, neighbours: List<String>): ScreenRedaction {
        val joined = Joined(texts.map(::prepared))
        val plain = Normalizer.plain(joined.text)
        // Every secret but the codes, resolved in one step, so that no rule cuts another's match (spec 12.6).
        val blocks = merged(tokens(plain.text) + ibans(plain.text) + jmbgs(plain.text) + cards(plain.text) + known(plain.text))
        val codes = codes(masked(plain.text, blocks), joined, plain, neighbours)
        val placed = (blocks + codes).sortedBy { it.range.first }.map { hit ->
            val source = plain.source(hit.range)
            source to vault.placeholderFor(hit.kind, hit.known ?: joined.text.substring(source))
        }
        return ScreenRedaction(texts, joined.split(placed))
    }

    // [text] as every rule reads it: without hidden characters, and with a literal placeholder of the screen in brackets,
    // so that only Kestrel's own placeholders reach the vault.
    private fun prepared(text: String): String =
        Placeholders.PATTERN.replace(Normalizer.visible(text)) { "(${it.value.substring(1, it.value.length - 1)})" }

    /**
     * [hits] with every set of overlapping hits merged into one range (spec 12.6), so that no rule cuts another's match: a
     * known code that a card window covers in part is hidden whole. The set takes the kind and the value of its widest
     * hit, a card's before others of the same width, and else the one that starts first, so that a JWT stays one token
     * and an IBAN whose digits hold a Luhn-valid window stays an IBAN.
     */
    private fun merged(hits: List<Hit>): List<Hit> {
        val blocks = mutableListOf<Hit>()
        var members = mutableListOf<Hit>()
        var end = -1
        fun close() {
            if (members.isEmpty()) return
            val range = members.first().range.first..end
            val lead = members.maxWith(compareBy<Hit> { it.range.last - it.range.first }.thenBy { it.kind == SecretKind.CARD }.thenBy { -it.range.first })
            blocks += if (members.size == 1) lead else Hit(range, lead.kind, lead.known)
            members = mutableListOf()
        }
        for (hit in hits.sortedWith(compareBy<Hit> { it.range.first }.thenByDescending { it.range.last })) {
            if (members.isNotEmpty() && hit.range.first > end) close()
            members += hit
            end = maxOf(end, hit.range.last)
        }
        close()
        return blocks
    }

    // [plain] with every block's characters as "#", which no rule reads as a digit, a letter or a gap, so that the codes
    // are found around the other secrets as they were found beside a placeholder.
    private fun masked(plain: String, blocks: List<Hit>): String {
        if (blocks.isEmpty()) return plain
        val out = StringBuilder(plain)
        for (block in blocks) for (at in block.range) out.setCharAt(at, '#')
        return out.toString()
    }

    /** Every value that the vault holds, where its characters appear again in [plain], with or without gaps between them. */
    private fun known(plain: String): List<Hit> = vault.known().flatMap { (kind, value) ->
        val pattern = when (kind) {
            SecretKind.OTP, SecretKind.CARD, SecretKind.JMBG -> Gaps.valuePattern(Vault.canonical(kind, value), digits = true)
            SecretKind.IBAN -> Gaps.valuePattern(Vault.canonical(kind, value))
            SecretKind.TOKEN -> Gaps.valuePattern(value, ignoreCase = false)
        }
        // A match is the known value itself, however the text splits it, so it keeps that value's placeholder.
        pattern?.findAll(plain)?.filter { !it.range.isEmpty() }?.map { Hit(it.range, kind, value) }?.toList().orEmpty()
    }

    private fun tokens(text: String): List<Hit> {
        val hits = TOKEN_PATTERNS.flatMap { pattern -> pattern.findAll(text).map { Hit(it.range, SecretKind.TOKEN) } }
        val generic = LONG_RUN.findAll(text).filter { match ->
            val run = match.value
            val mixed = run.any(Char::isUpperCase) && run.any(Char::isLowerCase) && run.any(Char::isDigit)
            val slug = '-' in run && run.split('-').all { part -> part.all { it.isLowerCase() || it.isDigit() } }
            (mixed || run.count(Char::isDigit) >= 8) && !slug
        }.map { Hit(it.range, SecretKind.TOKEN) }
        return hits + generic
    }

    /**
     * IBANs. For a country of the table ([Checksums.IBAN_LENGTHS]), its length of letters and digits from the country
     * code, with any run of gaps ([Gaps.RUN_CHARS]) between any two of them, which no letter or digit follows; for any
     * other country, a run that is written without spaces or in groups of four (the last one shorter), of which the longest
     * run of whole groups that passes mod 97 counts, so that a currency code or a year after it does not hide it (review
     * 5A-34 Minor 2); such a run in small letters is none (Minor 3). Mod 97 decides. A start that is no IBAN leaves the
     * search at its next character, so that it never hides an IBAN that starts inside it.
     */
    private fun ibans(text: String): List<Hit> {
        val hits = mutableListOf<Hit>()
        var from = 0
        while (true) {
            val start = IBAN_START.find(text, from) ?: return hits
            val at = start.range.first
            val length = Checksums.IBAN_LENGTHS[text.substring(at, at + 2).uppercase()]
            val hit = if (length != null) spannedIban(text, at, length) else IBAN.matchAt(text, at)?.let { grouped(text, it) }
            if (hit != null) hits += hit
            from = (hit?.range?.last ?: at) + 1
        }
    }

    // An IBAN of [length] letters and digits from [at], with runs of gaps between them, which no letter or digit follows.
    // Its letters after the country code are capitals, or small letters when the country code is in small letters, so
    // that the words of a sentence after "RS35" never fill it.
    private fun spannedIban(text: String, at: Int, length: Int): Hit? {
        val letters = if (text[at].isLowerCase() && text[at + 1].isLowerCase()) 'a'..'z' else 'A'..'Z'
        val positions = arrayListOf(at, at + 1)
        var index = at + 2
        while (positions.size < length && index < text.length) {
            val char = text[index]
            when {
                char in letters || char in '0'..'9' -> positions += index
                char !in Gaps.RUN_CHARS -> break
            }
            index++
        }
        if (positions.size < length || text.getOrNull(positions.last() + 1)?.let { it.isLetterOrDigit() } == true) return null
        val compact = positions.joinToString("") { text[it].uppercaseChar().toString() }
        return Hit(at..positions.last(), SecretKind.IBAN).takeIf { Checksums.iban(compact) }
    }

    // An IBAN of a country outside the table: the longest run of whole groups without small letters that passes mod 97.
    private fun grouped(text: String, match: MatchResult): Hit? {
        val positions = match.value.indices.filter { match.value[it].isLetterOrDigit() }.map { match.range.first + it }
        val compact = positions.joinToString("") { text[it].uppercaseChar().toString() }
        val ends = positions.indices.filter { it == positions.lastIndex || positions[it + 1] != positions[it] + 1 }.map { it + 1 }.reversed()
        val found = ends.filter { end -> positions.take(end).none { text[it].isLowerCase() } }.firstOrNull { Checksums.iban(compact.substring(0, it)) }
        return found?.let { Hit(match.range.first..positions[it - 1], SecretKind.IBAN) }
    }

    private fun jmbgs(text: String): List<Hit> =
        THIRTEEN.findAll(text).filter { Checksums.jmbg(it.value) }.map { Hit(it.range, SecretKind.JMBG) }.toList()

    /** Card numbers: each run of digit groups that holds a card, whole ([Gaps.cardRuns]; review B M7, review 2 M3). */
    private fun cards(text: String): List<Hit> = Gaps.cardRuns(text).map { Hit(it, SecretKind.CARD) }

    /**
     * One-time codes in [masked] (the plain form with the other secrets masked): 4 to 8 digits, also in up to three groups
     * split by one space or dash ([Gaps.CODE_GAP]), never across a line break, within 40 characters of a keyword, or with
     * a keyword anywhere in the text before or after the code's text in [joined], or in [neighbours].
     */
    private fun codes(masked: String, joined: Joined, plain: Plain, neighbours: List<String>): List<Hit> {
        val candidates = CODE.findAll(masked).filter { it.value.count(Char::isDigit) in 4..8 && !inNumber(masked, it.range) }.toList()
        if (candidates.isEmpty()) return emptyList()
        if (neighbours.any { keywordRanges(it).isNotEmpty() }) return candidates.map { Hit(it.range, SecretKind.OTP) }
        val keywords = keywordRanges(masked)
        val texts = keywords.mapTo(HashSet()) { joined.textAt(plain.source(it).first) }
        return candidates.filter { candidate ->
            val text = joined.textAt(plain.source(candidate.range).first)
            text - 1 in texts || text + 1 in texts || keywords.any { keyword ->
                val gap = if (keyword.last < candidate.range.first) candidate.range.first - keyword.last else keyword.first - candidate.range.last
                gap <= NEAR
            }
        }.map { Hit(it.range, SecretKind.OTP) }
    }

    /**
     * Whether the digits at [range] are part of a longer number, such as a phone number: a "+" before them, or another
     * digit across one gap on either side (review 2 M4), by a code's gap rule ([Gaps.CODE_CHARS]): never a line break.
     */
    private fun inNumber(text: String, range: IntRange): Boolean {
        fun at(index: Int) = text.getOrNull(index)
        val before = at(range.first - 1)
        if (before == '+') return true
        if (before in GAPS && (at(range.first - 2)?.isDigit() == true || at(range.first - 2) == '+')) return true
        val after = at(range.last + 1)
        return after in GAPS && at(range.last + 2)?.isDigit() == true
    }

    /** Where the code keywords stand in [text], found on the folded text and mapped back to [text]. */
    private fun keywordRanges(text: String): List<IntRange> {
        val folded = Normalizer.withOffsets(text)
        val words = folded.words.map { folded.text.substring(it) }
        return words.indices.filter { words[it] in KEYWORDS }.map { folded.span(it, it + 1) }
    }

    private companion object {
        const val NEAR = 40

        val CODE_GAP = Gaps.CODE_GAP
        val GAPS = Gaps.CODE_CHARS
        val KEYWORDS = setOf("code", "codes", "kod", "kodovi", "sifra", "pin", "otp", "verification", "verifikacioni", "lozinka", "password")
        // Up to three groups ("12 34 56"); a longer number, such as a phone number, has more than 8 digits (review 2-2 New 3).
        val CODE = Regex("(?<![0-9A-Za-z])[0-9]{1,8}(?:$CODE_GAP[0-9]{1,8}){0,2}(?![0-9A-Za-z])")
        val THIRTEEN = Regex("(?<![0-9])[0-9]{13}(?![0-9])")
        val IBAN_START = Regex("(?<![A-Za-z0-9])[A-Za-z]{2}[0-9]{2}")
        val IBAN = Regex("[A-Za-z]{2}[0-9]{2}(?:[A-Za-z0-9]{11,30}|(?:${Gaps.RUN}[A-Za-z0-9]{4}){2,8}(?:${Gaps.RUN}[A-Za-z0-9]{1,3})?)(?![A-Za-z0-9])")
        val LONG_RUN = Regex("(?<![A-Za-z0-9_-])[A-Za-z0-9_-]{32,}(?![A-Za-z0-9_-])")
        val TOKEN_PATTERNS = listOf(
            Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"),
            Regex("(?<![A-Za-z0-9])sk-[A-Za-z0-9_-]{16,}"),
            Regex("(?<![A-Za-z0-9])sk_live_[A-Za-z0-9]{16,}"),
            Regex("(?<![A-Za-z0-9])gh[po]_[A-Za-z0-9]{20,}"),
            Regex("(?<![A-Za-z0-9])github_pat_[A-Za-z0-9_]{20,}"),
            Regex("(?<![A-Za-z0-9])xox[abprs]-[A-Za-z0-9-]{10,}"),
            Regex("(?<![A-Za-z0-9])AKIA[A-Z0-9]{16}(?![A-Za-z0-9])"),
            Regex("(?<![A-Za-z0-9])AIza[A-Za-z0-9_-]{35}(?![A-Za-z0-9_-])"),
        )
    }
}

/**
 * A screen's texts after the one pass ([Redactor.screen]): [texts] by the index of the input, each without hidden
 * characters and with its parts of every secret replaced.
 */
class ScreenRedaction internal constructor(private val inputs: List<String>, val texts: List<String>) {
    /** Whether the pass changed the text at [index], so that a screenshot's mask covers it (design D20). */
    fun changed(index: Int): Boolean = texts[index] != inputs[index]

    override fun toString(): String = "ScreenRedaction(texts=${texts.size})"
}

/**
 * The one map between a screen's texts and their joined form (spec 12.6): the texts joined by line breaks, and each
 * range of the joined text mapped back to the texts by position, never by searching for a part's characters.
 */
internal class Joined(private val texts: List<String>) {
    val text: String = texts.joinToString("\n")

    // Where each text starts in [text], and one more entry past the end.
    private val starts = IntArray(texts.size + 1).also { starts ->
        for (index in texts.indices) starts[index + 1] = starts[index] + texts[index].length + 1
    }

    /** The index of the text that holds [offset] of the joined text (a line break between two texts belongs to the first). */
    fun textAt(offset: Int): Int {
        var low = 0
        var high = texts.size - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (starts[middle] <= offset) low = middle else high = middle - 1
        }
        return low
    }

    /**
     * The texts with each of [parts] (ranges of the joined text, in order and apart, each with its replacement) replaced
     * where it covers a text, in one sweep: a part that spans several texts is written into each of them, at the place of
     * the characters that it covers there, and a text's piece with no letter or digit stays as it is.
     */
    fun split(parts: List<Pair<IntRange, String>>): List<String> {
        val pieces = List(texts.size) { mutableListOf<Pair<IntRange, String>>() }
        var index = 0
        for ((range, replacement) in parts) {
            while (index + 1 < texts.size && starts[index + 1] <= range.first) index++
            var at = index
            while (at < texts.size && starts[at] <= range.last) {
                val from = maxOf(range.first, starts[at]) - starts[at]
                val to = minOf(range.last + 1, starts[at] + texts[at].length) - starts[at]
                if (from < to && texts[at].substring(from, to).any(Char::isLetterOrDigit)) pieces[at] += (from until to) to replacement
                at++
            }
        }
        return texts.mapIndexed { position, text ->
            if (pieces[position].isEmpty()) return@mapIndexed text
            val out = StringBuilder(text.length)
            var last = 0
            for ((range, replacement) in pieces[position]) {
                out.append(text, last, range.first).append(replacement)
                last = range.last + 1
            }
            out.append(text, last, text.length).toString()
        }
    }
}
