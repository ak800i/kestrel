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
 *   prove (its letters after the country code in capitals, or all in small letters), may be split anywhere by any run of
 *   gaps ([RUN_CHARS]: spaces, dashes and line breaks, blank lines and the spaces around them included), also across the
 *   texts of a screen: an exact or a checksummed match cannot become a false one with a wider gap.
 * - **A number that a checksum proves** ([checkedRuns]): a card ([CARD]) in a maximal run of digit groups joined by runs
 *   of gaps ([CARD_GAP_CHARS], which add the dot, slash, brackets, middle dot and bullet), every window from a group's
 *   start to a group's end with 13 to 19 digits that pass the Luhn check, overlapping windows as one card; a JMBG
 *   ([JMBG]) as 13 digits that its control rule proves, which only the texts of a screen may split. A number joins
 *   several texts only where the screen's structure lets it ([Joined.joins]: plain texts inside one line, or on lines
 *   that stand right after one another and are not interactive) and only when its groups have the sizes of the rule's
 *   groups ([DigitRule.joinedGroups]).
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

    /**
     * The gaps between a card's groups in the plain form: [RUN_CHARS], and the separators that a card is also printed or
     * read with: ".", "/", "(", ")", the middle dot "·" and the bullet "•", alone or mixed with the others.
     */
    val CARD_GAP_CHARS: Set<Char> = RUN_CHARS + setOf('.', '/', '(', ')', '\u00B7', '\u2022')

    /**
     * A kind of number that a checksum proves: the [gaps] between its groups, its length in [digits], whether a text may
     * split it at its own gaps ([gapsInText]), the sizes of its groups in a number that joins several texts
     * ([joinedGroups]), whether the last of those groups may be shorter, 1 or 2 digits ([shortLast]), and the [check]
     * that proves it.
     */
    class DigitRule(
        val gaps: Set<Char>,
        val digits: IntRange,
        val gapsInText: Boolean,
        val joinedGroups: IntRange,
        val shortLast: Boolean,
        val check: (String) -> Boolean,
    )

    /**
     * A card: groups joined by [CARD_GAP_CHARS], 13 to 19 digits that pass the Luhn check. Across texts its groups hold
     * 3 to 6 digits, and its last group may hold 1 or 2 (4-4-4-2, 4-4-4-1), as no row of a picker's cells or of short
     * numbers does.
     */
    val CARD = DigitRule(CARD_GAP_CHARS, 13..19, gapsInText = true, joinedGroups = 3..6, shortLast = true, check = Checksums::luhn)

    /**
     * A JMBG: 13 digits that its control rule proves, without a gap inside a text, which only the texts of a screen split,
     * each into a part of at least 3 digits.
     */
    val JMBG = DigitRule(RUN_CHARS, 13..13, gapsInText = false, joinedGroups = 3..10, shortLast = false, check = Checksums::jmbg)

    /**
     * The numbers of [rule] in [plain] (a plain form, whose digits are ASCII, of one text or of a screen's texts joined;
     * [textAt] gives the text of a position): in each maximal run of digit groups joined by runs of the rule's gaps, every
     * window from a group's start to a group's end whose digits pass the rule. Inside one text, a window joins groups at
     * the text's own gaps only when the rule lets it. A window joins two texts only where [joins] lets it (the screen's
     * structure, [Joined.joins]), and only when each of its groups holds [DigitRule.joinedGroups] digits, but for a last
     * group of 1 or 2 digits where the rule allows one ([DigitRule.shortLast]). It gives the union of those windows, merged
     * where they overlap: a real card is such a window, so it is always covered whole, while the run's other numbers,
     * such as phone numbers or dates beside it, stay unless a window that passes holds them too. It reads the text once,
     * and each group at most once for every one of the groups that start at most 19 digits before it, so its time grows
     * linearly with the text.
     */
    fun checkedRuns(plain: String, textAt: (Int) -> Int, joins: (Int, Int) -> Boolean, rule: DigitRule): List<IntRange> {
        val found = mutableListOf<IntRange>()
        var index = 0
        while (index < plain.length) {
            if (plain[index] !in '0'..'9') {
                index++
                continue
            }
            val groups = mutableListOf<Group>()
            var at = index
            while (true) {
                val start = at
                while (at < plain.length && plain[at] in '0'..'9') at++
                groups += Group(start until at, textAt(start))
                var next = at
                while (next < plain.length && plain[next] in rule.gaps) next++
                if (next == at || next >= plain.length || plain[next] !in '0'..'9') break
                at = next
            }
            found += windows(plain, groups, joins, rule)
            index = at
        }
        return found
    }

    private class Group(val range: IntRange, val text: Int) {
        val size: Int get() = range.last - range.first + 1
    }

    // The union of the windows of [groups] that pass [rule], merged where they overlap. The windows come in the order of
    // their first group, so one pass merges them.
    private fun windows(plain: String, groups: List<Group>, joins: (Int, Int) -> Boolean, rule: DigitRule): List<IntRange> {
        val merged = mutableListOf<IntRange>()
        val digits = StringBuilder(rule.digits.last)
        for (first in groups.indices) {
            digits.setLength(0)
            // Whether every group so far has a joined group's size, and whether the window joins several texts.
            var sized = true
            var joinsTexts = false
            var end = -1
            for (last in first until groups.size) {
                val group = groups[last]
                if (last > first) {
                    val previous = groups[last - 1]
                    if (group.text == previous.text && !rule.gapsInText) break
                    if (group.text != previous.text) {
                        if (!sized || !joins(previous.text, group.text)) break
                        joinsTexts = true
                    }
                }
                val fits = group.size in rule.joinedGroups
                // A short last group closes a window that joins texts; any other group of another size ends it before.
                val closes = joinsTexts && !fits && rule.shortLast && group.size <= 2
                if (joinsTexts && !fits && !closes) break
                if (digits.length + group.size > rule.digits.last) break
                digits.append(plain, group.range.first, group.range.last + 1)
                if (digits.length in rule.digits && rule.check(digits.toString())) end = group.range.last
                if (closes) break
                sized = sized && fits
            }
            if (end < 0) continue
            val previous = merged.lastOrNull()
            if (previous != null && groups[first].range.first <= previous.last) {
                merged[merged.lastIndex] = previous.first..maxOf(previous.last, end)
            } else {
                merged += groups[first].range.first..end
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
 * One line of a screen for the redactor's one pass ([Redactor.screen]; spec 12.6): an element's line of the observation
 * or an OCR box, given in the screen's one reading order (`ReadingOrder` of `:core:screen-model`). [visualLine] numbers
 * the visual line on which it stands, which the lines of one visual line share; [context] holds the indices of the other
 * lines whose keywords count for its codes, such as the row that holds it; [continues] says that it goes on from the
 * line before it as the next line of one wrapped paragraph does (`ReadingOrder.continues`); [interactive] says that its
 * element, or an ancestor that receives its click, is clickable or editable; and [adjacent] says that it stands right
 * after the line before it on the same visual line (`ReadingOrder.adjacent`). The visual lines are numbered from 0 in
 * reading order.
 */
class ScreenLine(
    val parts: List<Part>,
    val visualLine: Int,
    val context: List<Int> = emptyList(),
    val continues: Boolean = false,
    val interactive: Boolean = false,
    val adjacent: Boolean = false,
) {
    /** A text of the line and its [role] on the screen. */
    class Part(val text: String, val role: Role = Role.TEXT) {
        /** Whether the screen shows the text as the line's content. */
        val shown: Boolean get() = role != Role.ASIDE

        override fun toString(): String = "Part(length=${text.length}, role=$role)"
    }

    /**
     * What a text is on the screen (spec 12.6), from the structure that the screen gives: whether the screen shows it, and
     * whether it is interactive.
     */
    enum class Role {
        /**
         * A text that the screen shows and that is no control's own label or field's value: the label of a text element,
         * a row's texts (also a clickable row's, whose line is [ScreenLine.interactive]), an OCR box.
         */
        TEXT,

        /** An editable field's value. */
        VALUE,

        /** The own label of a clickable element that is not a field, such as a key, a button or a picker's cell. */
        CONTROL,

        /**
         * A text that the screen does not show as content: a field's name (its description, or its hint, which an empty
         * field shows but which holds no value), a suggested name, a state description, or a copy of a box that OCR read
         * twice.
         */
        ASIDE,
    }

    override fun toString(): String = "ScreenLine(parts=${parts.size}, visualLine=$visualLine)"
}

/**
 * Replaces secrets with typed placeholders in every text that goes into a request (design D17 of sub-project 5; spec
 * 12.6): one-time codes near a keyword ([KeywordScope]), card numbers that pass the Luhn check, IBANs with a valid
 * checksum, JMBG numbers and access tokens. Phone numbers and e-mail addresses stay. Each text is redacted exactly once,
 * when it enters the conversation, before it is quoted; a value that the [vault] already holds is replaced wherever it
 * appears later, with or without a keyword. A literal placeholder in untrusted text becomes `(KIND_n)` first, so that
 * only Kestrel's own placeholders reach the vault. It reads a text, and gives it back, without its hidden characters
 * ([Normalizer.visible]), which the model never sees, so that a zero-width space between a card number's groups hides
 * nothing; the quoting deletes them before it already (`Quoting.clean`). Its patterns read the text's plain form ([Gaps]).
 *
 * A screen's texts go through one pass ([screen]): every rule reads them joined by line breaks ([Joined]), the texts that
 * the screen shows in their reading order first, so that a secret that several elements or OCR boxes split is found, and
 * each match maps back to the texts by its position. Each rule says which joints between texts it crosses: an exact
 * value and a table IBAN cross any; a card and a JMBG cross one only between plain texts inside one line, or on lines
 * that stand right after one another on a visual line and are not interactive ([Joined.joins]), with groups of a card's
 * sizes; a token crosses only the joint of a wrapped
 * paragraph; a code crosses none, but a row of fields or texts that show one character each is read as one code
 * ([codeRows]). There is no second rule for a single text: [redact] is the pass over one line of one text.
 */
class Redactor(val vault: Vault) {
    // A secret's range in the joined plain form, its kind, and the value that the vault keeps when the rule knows it.
    private class Hit(val range: IntRange, val kind: SecretKind, val value: String? = null)

    /**
     * [text] redacted as one line of one text, with [neighbours], the texts beside it on the screen or in the same data
     * line, as its context for the codes' keywords.
     */
    fun redact(text: String, neighbours: List<String> = emptyList()): String {
        val line = ScreenLine(listOf(ScreenLine.Part(text)), visualLine = 0)
        return pass(listOf(line), nearby = neighbours.any { keywordRanges(it).isNotEmpty() }).lines.single().single()
    }

    /**
     * A screen's [lines], in their reading order (elements and OCR boxes alike), redacted in one pass (spec 12.6): a card,
     * a known value, an IBAN, a JMBG, a token or a code that the texts show, also across several of them, becomes one
     * placeholder in each text that shows a part of it.
     */
    fun screen(lines: List<ScreenLine>): ScreenRedaction = pass(lines, nearby = false)

    private fun pass(lines: List<ScreenLine>, nearby: Boolean): ScreenRedaction {
        val joined = Joined(lines, ::prepared)
        val plain = joined.plain
        // Every secret but the codes, resolved in one step, so that no rule cuts another's match (spec 12.6).
        val blocks = merged(
            tokens(joined) + ibans(plain) + checked(joined, Gaps.JMBG, SecretKind.JMBG) + checked(joined, Gaps.CARD, SecretKind.CARD) + known(plain),
        )
        val masked = masked(plain, blocks)
        val scope = KeywordScope(joined, keywordRanges(masked), nearby)
        val codes = codes(masked, scope) + codeRows(masked, joined, scope)
        val placed = (blocks + codes).sortedBy { it.range.first }.map { hit ->
            hit.range to vault.placeholderFor(hit.kind, hit.value ?: joined.value(hit.range))
        }
        return ScreenRedaction(lines, joined.split(placed))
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
            blocks += if (members.size == 1) lead else Hit(range, lead.kind, lead.value)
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

    /**
     * Tokens, in the joined texts with the joints of each wrapped paragraph removed ([Joined.unwrapped]), so that a key
     * that OCR splits into one box per line is found whole, while a token never joins two texts otherwise.
     */
    private fun tokens(joined: Joined): List<Hit> {
        val unwrapped = joined.unwrapped()
        val text = unwrapped.text
        val prefixed = TOKEN_PATTERNS.flatMap { pattern -> pattern.findAll(text).map { it.range }.toList() }
        val generic = LONG_RUN.findAll(text).filter { match ->
            val run = match.value
            val mixed = run.any(Char::isUpperCase) && run.any(Char::isLowerCase) && run.any(Char::isDigit)
            val slug = '-' in run && run.split('-').all { part -> part.all { it.isLowerCase() || it.isDigit() } }
            (mixed || run.count(Char::isDigit) >= 8) && !slug
        }.map { it.range }.toList()
        return (prefixed + generic).map { Hit(unwrapped.plainRange(it), SecretKind.TOKEN) }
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

    /** The numbers of [rule] (cards and JMBGs; [Gaps.checkedRuns]; review B M7, review 2 M3), whole, as [kind]. */
    private fun checked(joined: Joined, rule: Gaps.DigitRule, kind: SecretKind): List<Hit> =
        Gaps.checkedRuns(joined.plain, joined::textAt, joined::joins, rule).map { Hit(it, kind) }

    /**
     * One-time codes in [masked] (the joined plain form with the other secrets masked): 4 to 8 digits, also in up to three
     * groups split by one space or dash ([Gaps.CODE_GAP]), never across a line break, where a keyword counts ([scope]).
     */
    private fun codes(masked: String, scope: KeywordScope): List<Hit> =
        CODE.findAll(masked).filter { it.value.count(Char::isDigit) in CODE_DIGITS && !inNumber(masked, it.range) && scope.covers(it.range) }
            .map { Hit(it.range, SecretKind.OTP) }.toList()

    /**
     * One-time codes that a screen shows one character per field or box: a row of 4 to 8 adjacent texts on one visual
     * line, each a field's value or a text that is not interactive ([ScreenLine.Role.VALUE], [ScreenLine.Role.TEXT]) and
     * each holding exactly one digit or mask ([CODE_MASKS]), is one code when it holds 4 to 8 digits and a keyword counts
     * for it ([KeywordScope.coversRow]). A text that holds only a code's gap, such as a dash between the third and the
     * fourth digit, keeps the row open and adds no cell. A control, such as a keypad's key, ends the row, so a keypad is
     * never a code; so does an empty field, which shows only its hint, which is not shown text. The digits joined are the
     * code's value; the cells of a mask and the dashes keep their characters. A known code across such texts is found by
     * the exact-value rule already ([known]).
     */
    private fun codeRows(masked: String, joined: Joined, scope: KeywordScope): List<Hit> {
        val hits = mutableListOf<Hit>()
        val cells = mutableListOf<Int>()
        val lines = mutableListOf<Int>()
        var visualLine = -1
        fun close() {
            val digits = cells.map { masked[it] }.filter { it in '0'..'9' }.joinToString("")
            if (cells.size in CODE_DIGITS && digits.length in CODE_DIGITS && scope.coversRow(lines)) {
                hits += Hit(cells.first()..cells.last(), SecretKind.OTP, digits)
            }
            cells.clear()
            lines.clear()
        }
        for (text in 0 until joined.shownCount) {
            val line = joined.lineOf(text)
            if (joined.visualLine(line) != visualLine) close()
            visualLine = joined.visualLine(line)
            val range = joined.range(text)
            if (joined.role(text) == ScreenLine.Role.CONTROL) {
                close()
                continue
            }
            if (gapOnly(masked, range)) continue
            val cell = cell(masked, range)
            if (cell < 0) {
                close()
                continue
            }
            cells += cell
            lines += line
        }
        close()
        return hits
    }

    // Whether [range] of [masked] holds a code's gap and nothing else.
    private fun gapOnly(masked: String, range: IntRange): Boolean = !range.isEmpty() && range.all { masked[it] in GAPS }

    // The position of the one character that [range] of [masked] holds besides spaces, when it is a digit or a mask; else -1.
    private fun cell(masked: String, range: IntRange): Int {
        var found = -1
        for (at in range) {
            if (masked[at] == ' ') continue
            if (found >= 0) return -1
            found = at
        }
        return found.takeIf { it >= 0 && (masked[it] in '0'..'9' || masked[it] in CODE_MASKS) } ?: -1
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

    /** Where the code keywords stand in [text], found on the folded text and mapped back to [text], in their order. */
    private fun keywordRanges(text: String): List<IntRange> {
        val folded = Normalizer.withOffsets(text)
        val words = folded.words.map { folded.text.substring(it) }
        return words.indices.filter { words[it] in KEYWORDS }.map { folded.span(it, it + 1) }
    }

    /**
     * Where a code's keyword counts (spec 12.6), the one definition, in visual lines: in the code's own text within [NEAR]
     * characters, anywhere in the other texts of its visual line (a row's other texts, a field's name, a text beside it),
     * on the visual lines right before and after its visual line, and in its line's [ScreenLine.context] (the row that
     * holds it); for [redact], also in its neighbours ([nearby]). It counts the texts with a keyword on each visual line
     * once, and finds a code's nearest keywords by a binary search, so that the codes are decided in time linear in the
     * screen's size.
     */
    private class KeywordScope(private val joined: Joined, private val keywords: List<IntRange>, private val nearby: Boolean) {
        private val keywordText = IntArray(keywords.size) { joined.textAt(keywords[it].first) }
        private val withKeyword = BooleanArray(joined.textCount)

        // How many texts of each visual line hold a keyword, and which lines hold one.
        private val keyedTexts = IntArray(joined.visualLineCount)
        private val keyedLines = BooleanArray(joined.lineCount)

        init {
            for (text in keywordText) {
                if (withKeyword[text]) continue
                withKeyword[text] = true
                val line = joined.lineOf(text)
                keyedTexts[joined.visualLine(line)]++
                keyedLines[line] = true
            }
        }

        /** Whether a keyword counts for the code at [code] of the joined plain form. */
        fun covers(code: IntRange): Boolean {
            val text = joined.textAt(code.first)
            val line = joined.lineOf(text)
            val own = if (withKeyword[text]) 1 else 0
            return near(code, text) || keyedTexts[joined.visualLine(line)] > own || around(line)
        }

        /** Whether a keyword counts for a row of cells in [lines], whose texts hold no keyword themselves. */
        fun coversRow(lines: List<Int>): Boolean = lines.any { line -> keyedTexts[joined.visualLine(line)] > 0 || around(line) }

        private fun around(line: Int): Boolean {
            val visual = joined.visualLine(line)
            return nearby || keyed(visual - 1) || keyed(visual + 1) || joined.context(line).any { keyedLines[it] }
        }

        private fun keyed(visual: Int): Boolean = visual in keyedTexts.indices && keyedTexts[visual] > 0

        // The keywords come in their order and never overlap a code, so the nearest one after the code is the first that
        // starts after it, and the nearest one before is the one before that.
        private fun near(code: IntRange, text: Int): Boolean {
            var low = 0
            var high = keywords.size
            while (low < high) {
                val middle = (low + high) / 2
                if (keywords[middle].first > code.last) high = middle else low = middle + 1
            }
            val after = low.takeIf { it < keywords.size && keywordText[it] == text }?.let { keywords[it].first - code.last <= NEAR } ?: false
            val before = (low - 1).takeIf { it >= 0 && keywordText[it] == text }?.let { code.first - keywords[it].last <= NEAR } ?: false
            return after || before
        }
    }

    private companion object {
        const val NEAR = 40

        /** How many digits a code holds, and how many texts a row of one character each may hold. */
        val CODE_DIGITS = 4..8

        /** The masks that a code's field shows in place of a digit. */
        val CODE_MASKS = setOf('*', '\u2022', '\u2219', '\u25CF')

        val GAPS = Gaps.CODE_CHARS
        val KEYWORDS = setOf("code", "codes", "kod", "kodovi", "sifra", "pin", "otp", "verification", "verifikacioni", "lozinka", "password")

        // Up to three groups ("12 34 56"); a longer number, such as a phone number, has more than 8 digits (review 2-2 New 3).
        val CODE = Regex("(?<![0-9A-Za-z])[0-9]{1,8}(?:${Gaps.CODE_GAP}[0-9]{1,8}){0,2}(?![0-9A-Za-z])")
        val IBAN_START = Regex("(?<![A-Za-z0-9])[A-Za-z]{2}[0-9]{2}")
        val IBAN = Regex("[A-Za-z]{2}[0-9]{2}(?:[A-Za-z0-9]{11,30}|(?:${Gaps.RUN}[A-Za-z0-9]{4}){2,8}(?:${Gaps.RUN}[A-Za-z0-9]{1,3})?)(?![A-Za-z0-9])")
        val LONG_RUN = Regex("(?<![A-Za-z0-9_-])[A-Za-z0-9_-]{32,}(?![A-Za-z0-9_-])")

        // Each pattern starts only where a run of its characters starts, so that a long run of "eyJ" is tried once, not
        // at each of its places: the search takes linear time.
        val TOKEN_PATTERNS = listOf(
            Regex("(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"),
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
 * A screen's lines after the one pass ([Redactor.screen]): [lines] by the index of the input, each line's texts in its
 * order, without hidden characters and with their parts of every secret replaced.
 */
class ScreenRedaction internal constructor(private val inputs: List<ScreenLine>, val lines: List<List<String>>) {
    /** Whether the pass changed a text of the line at [index], so that a screenshot's mask covers it (design D20). */
    fun changed(index: Int): Boolean = lines[index] != inputs[index].parts.map { it.text }

    override fun toString(): String = "ScreenRedaction(lines=${lines.size})"
}

/**
 * The one map between a screen's texts and their joined plain form (spec 12.6). The pass reads the texts that the screen
 * shows ([ScreenLine.Part.shown]) in their reading order, and after them the texts that it does not show, so that a
 * field's name or description never stands between two values; each text in its plain form ([Normalizer.plain]), joined
 * by line breaks. Each range of the joined form maps back to the texts by position, never by searching for a part's
 * characters.
 */
internal class Joined(private val lines: List<ScreenLine>, prepare: (String) -> String) {
    private class Slot(val line: Int, val part: Int)

    private val slots: List<Slot> = lines.flatMapIndexed { index, line -> line.parts.indices.filter { line.parts[it].shown }.map { Slot(index, it) } } +
        lines.flatMapIndexed { index, line -> line.parts.indices.filter { !line.parts[it].shown }.map { Slot(index, it) } }

    /** How many texts the screen shows; they are the texts 0 until [shownCount], in reading order. */
    val shownCount: Int = lines.sumOf { line -> line.parts.count { it.shown } }

    private val sources: List<String> = slots.map { prepare(lines[it.line].parts[it.part].text) }
    private val plains: List<Plain> = sources.map(Normalizer::plain)

    /** The texts' plain forms joined by line breaks. */
    val plain: String = plains.joinToString("\n") { it.text }

    // Where each text starts in [plain], and one more entry past the end.
    private val starts = IntArray(slots.size + 1).also { starts ->
        for (index in slots.indices) starts[index + 1] = starts[index] + plains[index].text.length + 1
    }

    val textCount: Int get() = slots.size

    val lineCount: Int get() = lines.size

    /** How many visual lines the lines stand on. */
    val visualLineCount: Int = (lines.maxOfOrNull { it.visualLine } ?: -1) + 1

    // For each text, the run of texts that a checksummed number may join it to: the plain texts of one line, and those of
    // lines that stand right after one another on a visual line when no such line is interactive. Every other text has a
    // run of its own.
    private val joinRuns = IntArray(slots.size).also { runs ->
        var next = 0
        for (text in slots.indices) {
            val continued = text > 0 && role(text) == ScreenLine.Role.TEXT && role(text - 1) == ScreenLine.Role.TEXT &&
                joinable(slots[text - 1].line, slots[text].line)
            runs[text] = if (continued) runs[text - 1] else next++
        }
    }

    // Whether texts of the lines [before] and [after], one right after the other, may join: inside one line, or from a
    // line that is not interactive to the next one, which stands right after it and is not interactive either.
    private fun joinable(before: Int, after: Int): Boolean =
        before == after || (after == before + 1 && lines[after].adjacent && !lines[after].interactive && !lines[before].interactive)

    /** The role of [text] on the screen. */
    fun role(text: Int): ScreenLine.Role = lines[slots[text].line].parts[slots[text].part].role

    /**
     * Whether a number that a checksum proves may join the texts [from] and [to] (spec 12.6): both are plain texts that
     * the screen shows, with only such texts between them, either inside one line (such as a clickable row's texts) or on
     * lines that stand right after one another on one visual line ([ScreenLine.adjacent]) and are not interactive. So a
     * column of numbers, a row of tabs or picker cells, a chart's spread axis labels and a field's value never join into
     * a card, while a card that a row's texts or a row of close texts or OCR boxes splits does.
     */
    fun joins(from: Int, to: Int): Boolean = joinRuns[from] == joinRuns[to]

    /** The index of the text that holds [offset] of [plain] (a line break between two texts belongs to the first). */
    fun textAt(offset: Int): Int {
        var low = 0
        var high = slots.size - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (starts[middle] <= offset) low = middle else high = middle - 1
        }
        return low
    }

    /** The line of [text]. */
    fun lineOf(text: Int): Int = slots[text].line

    /** Where [text] stands in [plain]. */
    fun range(text: Int): IntRange = starts[text] until starts[text] + plains[text].text.length

    fun visualLine(line: Int): Int = lines[line].visualLine

    fun context(line: Int): List<Int> = lines[line].context

    /**
     * [plain] without the line breaks that join two lines of one wrapped paragraph: before the first shown text of a line
     * that [ScreenLine.continues] the line before it, when the text before it is that line's last shown text.
     */
    fun unwrapped(): Unwrapped {
        val out = StringBuilder(plain.length)
        val positions = IntArray(plain.length)
        for (text in slots.indices) {
            if (text > 0 && !wraps(text)) {
                positions[out.length] = starts[text] - 1
                out.append('\n')
            }
            for (at in range(text)) {
                positions[out.length] = at
                out.append(plain[at])
            }
        }
        return Unwrapped(out.toString(), positions)
    }

    private fun wraps(text: Int): Boolean =
        text in 1 until shownCount && lines[slots[text].line].continues && slots[text - 1].line == slots[text].line - 1

    /** [plain] with some joints removed ([unwrapped]), and the place in [plain] of each of its characters. */
    class Unwrapped(val text: String, private val positions: IntArray) {
        fun plainRange(range: IntRange): IntRange = positions[range.first]..positions[range.last]
    }

    /** The characters that [range] of [plain] covers in the texts, text by text, without the line breaks that join them. */
    fun value(range: IntRange): String = pieces(range).joinToString("") { (text, source) -> sources[text].substring(source) }

    /**
     * Each line's texts with each of [parts] (ranges of [plain], in order and apart, each with its replacement) replaced
     * where it covers a text: a part that spans several texts is written into each of them, at the place of the
     * characters that it covers there, and a text's piece with no letter or digit stays as it is.
     */
    fun split(parts: List<Pair<IntRange, String>>): List<List<String>> {
        val replaced = List(slots.size) { mutableListOf<Pair<IntRange, String>>() }
        for ((range, replacement) in parts) {
            for ((text, source) in pieces(range)) {
                if (sources[text].substring(source).any(Char::isLetterOrDigit)) replaced[text] += source to replacement
            }
        }
        val texts = sources.mapIndexed { index, text ->
            if (replaced[index].isEmpty()) return@mapIndexed text
            val out = StringBuilder(text.length)
            var last = 0
            for ((range, replacement) in replaced[index]) {
                out.append(text, last, range.first).append(replacement)
                last = range.last + 1
            }
            out.append(text, last, text.length).toString()
        }
        val byLine = lines.map { line -> arrayOfNulls<String>(line.parts.size) }
        for ((index, slot) in slots.withIndex()) byLine[slot.line][slot.part] = texts[index]
        return byLine.map { line -> line.map { it!! } }
    }

    // The texts that [range] of [plain] covers, each with the range of its source that the covered characters came from.
    private fun pieces(range: IntRange): List<Pair<Int, IntRange>> {
        val pieces = mutableListOf<Pair<Int, IntRange>>()
        var text = textAt(range.first)
        while (text < slots.size && starts[text] <= range.last) {
            val from = maxOf(range.first, starts[text]) - starts[text]
            val to = minOf(range.last + 1, starts[text] + plains[text].text.length) - starts[text]
            if (from < to) pieces += text to plains[text].source(from until to)
            text++
        }
        return pieces
    }
}
