package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer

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
 *   in any grouping. A card that a screen shows across several texts is found in the texts joined ([ScreenCards]).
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
 */
class Redactor(val vault: Vault) {
    private class Hit(val range: IntRange, val kind: SecretKind)

    /**
     * [text] redacted, with [neighbours], the texts beside it on the screen or in the same data line, for the codes'
     * keywords, and [cards], the cards that the screen shows across several texts ([screenCards]). The vault's known
     * values with letters (IBANs and tokens), which no card can hold, are replaced first; the finders run before the
     * known numbers (codes, cards and JMBGs), so that a known code that equals a card's group never cuts the card's run
     * (spec 12.6).
     */
    fun redact(text: String, neighbours: List<String> = emptyList(), cards: ScreenCards = ScreenCards.NONE): String {
        var result = replaceKnown(cards.apply(prepared(text)), LETTERED)
        for (finder in listOf(::tokens, ::ibans, ::jmbgs, ::cards)) result = replace(result, found(result, finder))
        result = replaceKnown(result, NUMBERS)
        return replace(result, found(result) { codes(it, neighbours) })
    }

    /**
     * The cards that a screen shows across several of its [texts] (spec 12.6), such as a card number that two elements or
     * two OCR boxes split: the card rule reads the texts joined by line breaks in their reading order, as the model reads
     * the observation, and each card that spans more than one text gets one placeholder, which [redact] writes, through
     * [ScreenCards.apply], in place of each text's part of it. A card inside one text is left to that text's own rule.
     */
    fun screenCards(texts: List<String>): ScreenCards {
        val shown = texts.map(::prepared)
        val starts = shown.runningFold(0) { at, text -> at + text.length + 1 }
        val joined = shown.joinToString("\n")
        val plain = Normalizer.plain(joined)
        val parts = mutableListOf<Pair<Regex, String>>()
        for (card in Gaps.cardRuns(plain.text).map(plain::source)) {
            val covered = shown.indices.filter { starts[it] <= card.last && card.first < starts[it] + shown[it].length }
            if (covered.size < 2) continue
            val placeholder = vault.placeholderFor(SecretKind.CARD, joined.substring(card))
            for (index in covered) {
                val part = joined.substring(maxOf(card.first, starts[index]), minOf(card.last + 1, starts[index] + shown[index].length))
                if (part.none(Char::isDigit)) continue
                parts += Regex("(?<!\\p{Nd})" + Regex.escape(part) + "(?!\\p{Nd})") to placeholder
            }
        }
        return ScreenCards(parts)
    }

    // [text] as every rule reads it: without hidden characters, and with a literal placeholder of the screen in brackets,
    // so that only Kestrel's own placeholders reach the vault.
    private fun prepared(text: String): String =
        Placeholders.PATTERN.replace(Normalizer.visible(text)) { "(${it.value.substring(1, it.value.length - 1)})" }

    // The hits of [finder] in [text]'s plain form, as ranges of [text].
    private fun found(text: String, finder: (String) -> List<Hit>): List<Hit> {
        val plain = Normalizer.plain(text)
        return finder(plain.text).map { Hit(plain.source(it.range), it.kind) }
    }

    private fun replace(text: String, hits: List<Hit>): String {
        if (hits.isEmpty()) return text
        // Of overlapping hits, the one that starts first wins, and of those the longest, so that a JWT stays one token.
        val kept = mutableListOf<Hit>()
        for (hit in hits.sortedWith(compareBy<Hit> { it.range.first }.thenByDescending { it.range.last })) {
            if (kept.none { it.range.last >= hit.range.first }) kept += hit
        }
        // Right to left, so that the earlier ranges stay where they are; the placeholders are numbered left to right.
        val placeholders = kept.map { vault.placeholderFor(it.kind, text.substring(it.range)) }
        val builder = StringBuilder(text)
        for (index in kept.indices.reversed()) builder.replace(kept[index].range.first, kept[index].range.last + 1, placeholders[index])
        return builder.toString()
    }

    /**
     * Every value of [kinds] that the vault holds, where its characters appear again, with or without separators between
     * them.
     */
    private fun replaceKnown(text: String, kinds: Set<SecretKind>): String {
        var result = text
        for ((kind, value) in vault.known()) {
            if (kind !in kinds) continue
            val pattern = when (kind) {
                SecretKind.OTP, SecretKind.CARD, SecretKind.JMBG -> Gaps.valuePattern(Vault.canonical(kind, value), digits = true)
                SecretKind.IBAN -> Gaps.valuePattern(Vault.canonical(kind, value))
                SecretKind.TOKEN -> Gaps.valuePattern(value, ignoreCase = false)
            } ?: continue
            // A match is the known value itself, however the text splits it, so it keeps that value's placeholder.
            result = Gaps.replace(result, pattern) { vault.placeholderFor(kind, value) }
        }
        return result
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
     * One-time codes: 4 to 8 digits, also in up to three groups split by one space or dash ([Gaps.CODE_GAP]), within 40
     * characters of a keyword or beside one.
     */
    private fun codes(text: String, neighbours: List<String>): List<Hit> {
        val candidates = CODE.findAll(text).filter { it.value.count(Char::isDigit) in 4..8 && !inNumber(text, it.range) }.toList()
        if (candidates.isEmpty()) return emptyList()
        if (neighbours.any { keywordRanges(it).isNotEmpty() }) return candidates.map { Hit(it.range, SecretKind.OTP) }
        val keywords = keywordRanges(text)
        return candidates.filter { candidate ->
            keywords.any { keyword ->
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
        val LETTERED = setOf(SecretKind.IBAN, SecretKind.TOKEN)
        val NUMBERS = setOf(SecretKind.OTP, SecretKind.CARD, SecretKind.JMBG)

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
 * The parts of the cards that a screen shows across several texts ([Redactor.screenCards]), each with its card's
 * placeholder. [apply] replaces each part where a text shows it, not next to another digit; a part that another text
 * also shows is replaced there too, which only hides more.
 */
class ScreenCards internal constructor(private val parts: List<Pair<Regex, String>>) {
    /** [text], prepared as the redactor reads it, with every part of a card replaced by its card's placeholder. */
    internal fun apply(text: String): String = parts.fold(text) { result, (part, placeholder) -> part.replace(result) { placeholder } }

    override fun toString(): String = "ScreenCards(parts=${parts.size})"

    companion object {
        val NONE = ScreenCards(emptyList())
    }
}
