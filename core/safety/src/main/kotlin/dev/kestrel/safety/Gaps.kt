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
 *   prove (its letters after the country code in capitals, or all in small letters), may be split anywhere by any run of
 *   gaps ([RUN_CHARS]: spaces, dashes and line breaks, blank lines and the spaces around them included), also across the
 *   texts of a screen: an exact or a checksummed match cannot become a false one with a wider gap.
 * - **A number that a checksum proves** ([checkedRuns]): a card ([CARD]) in a maximal run of digit groups joined by runs
 *   of gaps ([CARD_GAP_CHARS], which add the dot, slash, brackets, middle dot and bullet), every window from a group's
 *   start to a group's end with 13 to 19 digits that pass the Luhn check, overlapping windows as one card; a JMBG
 *   ([JMBG]) as 13 digits that its control rule proves, which only the texts of a screen may split. A number joins
 *   several texts only where the screen's structure lets it ([Joined.joins]: plain texts inside one line, or on lines
 *   that stand right after one another and are not interactive; fields' values on lines that stand right after one
 *   another) and only when its groups have the sizes of the rule's groups ([DigitRule.joinedGroups]).
 * - **A code**, a short group found near a keyword, splits only at one space or dash ([CODE_GAP]), and so does the rule
 *   that makes a code part of a longer number ([CODE_CHARS]), because the model reads a code alone on its line. Inside one
 *   text that holds a code keyword, one line break also splits a code ([CODE_LINE_GAP]) where its groups are no code alone,
 *   as an element's text that keeps its line breaks shows "Verification code: 482", a line break and "913" (plan 9B, A80).
 */
internal object Gaps {
    /** The gaps of a code in the plain form: one space or dash, never a line break. */
    val CODE_CHARS: Set<Char> = setOf(' ', '-')

    /** A gap between a code's groups. */
    val CODE_GAP: String = CODE_CHARS.joinToString("", prefix = "[", postfix = "]")

    /** A gap between a code's groups inside one text that holds a code keyword: [CODE_GAP] or one line break. */
    val CODE_LINE_GAP: String = "(?:$CODE_GAP|\\n)"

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
