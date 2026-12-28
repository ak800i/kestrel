package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer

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
 * that stand right after one another on a visual line and are not interactive, or between fields' values on lines that
 * stand right after one another on a visual line ([Joined.joins]), with groups of a card's sizes; a token crosses only
 * the joint of a wrapped paragraph; a code crosses none, and a line break inside a text only in a text that holds its
 * keyword ([codes]), but a row of fields or texts that show one character each is read as one code ([codeRows]). There is
 * no second rule for a single text: [redact] is the pass over one line of one text.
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

    /** [text] redacted as [redact] does alone, with the place of each secret in it, so that it can be read in parts. */
    fun placed(text: String): RedactedText {
        val joined = Joined(listOf(ScreenLine(listOf(ScreenLine.Part(text)), visualLine = 0)), ::prepared)
        return joined.first(placed(joined, nearby = false))
    }

    /**
     * A screen's [lines], in their reading order (elements and OCR boxes alike), redacted in one pass (spec 12.6): a card,
     * a known value, an IBAN, a JMBG, a token or a code that the texts show, also across several of them, becomes one
     * placeholder in each text that shows a part of it.
     */
    fun screen(lines: List<ScreenLine>): ScreenRedaction = pass(lines, nearby = false)

    private fun pass(lines: List<ScreenLine>, nearby: Boolean): ScreenRedaction {
        val joined = Joined(lines, ::prepared)
        return ScreenRedaction(lines, joined.split(placed(joined, nearby)))
    }

    // The ranges of [joined]'s plain form that hold a secret, in their order, each with its placeholder.
    private fun placed(joined: Joined, nearby: Boolean): List<Pair<IntRange, String>> {
        val plain = joined.plain
        // Every secret but the codes, resolved in one step, so that no rule cuts another's match (spec 12.6).
        val blocks = merged(
            tokens(joined) + ibans(plain) + checked(joined, Gaps.JMBG, SecretKind.JMBG) + checked(joined, Gaps.CARD, SecretKind.CARD) + known(plain),
        )
        val masked = masked(plain, blocks)
        val scope = KeywordScope(joined, keywordRanges(masked), nearby)
        val codes = codes(masked, joined, scope) + codeRows(masked, joined, scope)
        return (blocks + codes).sortedBy { it.range.first }.map { hit ->
            hit.range to vault.placeholderFor(hit.kind, hit.value ?: joined.value(hit.range))
        }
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
     * One-time codes in [masked] (the joined plain form with the other secrets masked) of [joined]: 4 to 8 digits, also in up
     * to three groups split by one space or dash ([Gaps.CODE_GAP]), where a keyword counts ([scope]). Inside one text that
     * holds a code keyword, one line break also splits a code ([Gaps.CODE_LINE_GAP]; plan 9B, A80), so that a code whose
     * groups the text's lines split is found, but only where its groups are no code alone: a code that a line shows alone
     * stays that line's code, and the numbers on the lines beside it stay.
     */
    private fun codes(masked: String, joined: Joined, scope: KeywordScope): List<Hit> {
        fun code(range: IntRange, digits: Int) = digits in CODE_DIGITS && !inNumber(masked, range) && scope.covers(range)
        val alone = CODE.findAll(masked).filter { code(it.range, it.value.count(Char::isDigit)) }.map { it.range }.toList()
        val split = mutableListOf<IntRange>()
        var from = 0
        while (true) {
            val match = CODE_LINES.find(masked, from) ?: break
            val range = match.range
            val text = joined.textAt(range.first)
            val found = '\n' in match.value && joined.textAt(range.last) == text && scope.holds(text) &&
                code(range, match.value.count(Char::isDigit)) && alone.none { it.first <= range.last && range.first <= it.last }
            if (found) split += range
            // A match that is no code goes on at its next group, which may start one.
            from = if (found) range.last + 1 else nextGroup(match.value)?.let { range.first + it } ?: (range.last + 1)
        }
        return (alone + split).sortedBy { it.first }.map { Hit(it, SecretKind.OTP) }
    }

    // Where the second group of a code's [match] starts in it, or null for a match of one group.
    private fun nextGroup(match: String): Int? {
        val gap = match.indexOfFirst { it !in '0'..'9' }.takeIf { it >= 0 } ?: return null
        return gap + 1
    }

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

        /** Whether the text [text] holds a keyword itself. */
        fun holds(text: Int): Boolean = withKeyword[text]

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

        // The same, with one line break as a gap too, for a code inside one text that holds a keyword (plan 9B, A80).
        val CODE_LINES = Regex("(?<![0-9A-Za-z])[0-9]{1,8}(?:${Gaps.CODE_LINE_GAP}[0-9]{1,8}){0,2}(?![0-9A-Za-z])")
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
