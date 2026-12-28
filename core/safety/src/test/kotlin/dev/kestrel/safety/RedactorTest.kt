package dev.kestrel.safety

import dev.kestrel.safety.testing.Growth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 16.2's redaction cases (design D17 and D32 items 13 and 14 of sub-project 5). */
class RedactorTest {
    private fun redactor() = Redactor(Vault())

    // A screen of one text per line, each on a visual line of its own unless [visual] gives the lines' visual lines, and
    // each of the role that [roles] gives (plain text unless it says otherwise). The lines are [interactive] or not, and
    // a line stands right after the line before it on its visual line when [adjacent] says so.
    private fun lines(
        texts: List<String>,
        visual: (Int) -> Int = { it },
        roles: (Int) -> ScreenLine.Role = { ScreenLine.Role.TEXT },
        interactive: Boolean = false,
        adjacent: Boolean = true,
    ): List<ScreenLine> = texts.mapIndexed { index, text ->
        val next = adjacent && index > 0 && visual(index - 1) == visual(index)
        ScreenLine(listOf(ScreenLine.Part(text, roles(index))), visual(index), interactive = interactive, adjacent = next)
    }

    private fun Redactor.screened(
        texts: List<String>,
        roles: (Int) -> ScreenLine.Role = { ScreenLine.Role.TEXT },
        interactive: Boolean = false,
        adjacent: Boolean = true,
        visual: (Int) -> Int = { it },
    ): List<String> = screen(lines(texts, visual, roles, interactive, adjacent)).lines.map { it.single() }

    private fun Redactor.screened(vararg texts: String): List<String> = screened(texts.toList())

    // A long text is read in parts whose places never move, also when the vault learns a value between two readings.
    @Test
    fun aPlacedTextGivesItsPartsWithEverySecretWhole() {
        val redactor = redactor()
        val text = "one 483920 two 483920"
        assertEquals(text, redactor.placed(text).part(0, text.length))
        redactor.redact("Your code is 483920")

        val placed = redactor.placed(text)

        assertEquals("one [OTP_1] two [OTP_1]", placed.part(0, text.length))
        assertEquals(listOf("one [OTP_1]", "[OTP_1] two ", "[OTP_1]"), listOf(placed.part(0, 7), placed.part(7, 15), placed.part(5, 8)))
        assertEquals(listOf(4, 10, 10, 12), listOf(placed.after(4), placed.after(5), placed.after(10), placed.after(12)))
    }

    @Test
    fun aCodeNearItsKeywordInEitherOrderAndBothScripts() {
        val redactor = redactor()

        assertEquals("Your verification code is [OTP_1]", redactor.redact("Your verification code is 483920"))
        assertEquals("[OTP_2] je vaš kôd", redactor.redact("517204 je vaš kôd"))
        assertEquals("Ваша шифра: [OTP_3]", redactor.redact("Ваша шифра: 7731"))
        assertEquals("PIN [OTP_4], lozinka [OTP_5]", redactor.redact("PIN 2468, lozinka 135-790"))
        assertEquals("Code: [OTP_6]", redactor.redact("Code: 482 913"))
    }

    @Test
    fun aCodeBesideItsKeywordInAnotherElementOfTheWindow() {
        val redactor = redactor()

        assertEquals("[OTP_1]", redactor.redact("483920", neighbours = listOf("Your verification code", "Expires in 10 minutes")))
        assertEquals("483920", redactor().redact("483920", neighbours = listOf("Your order", "Expires in 10 minutes")))
    }

    @Test
    fun numbersWithoutAKeywordDatesAmountsAndPhoneNumbersStay() {
        val redactor = redactor()
        for (text in listOf(
            "Meet at 1530 in room 4012", "20.11.2026", "Total 1500 RSD", "+381 60 1234567", "Call 064 123 4567",
            "ana@example.com", "Order 55821 shipped",
        )) {
            assertEquals(text, text, redactor.redact(text))
        }
    }

    @Test
    fun aCardNumberThatPassesLuhnAlsoBeforeAYear() {
        val redactor = redactor()

        assertEquals("Card [CARD_1] exp 12/27", redactor.redact("Card 4111 1111 1111 1111 exp 12/27"))
        assertEquals("[CARD_2] 2027", redactor.redact("5500-0000-0000-0004 2027"))
        assertEquals("4111 1111 1111 1112", redactor.redact("4111 1111 1111 1112"))
    }

    @Test
    fun ibansWithAValidChecksumAndValidJmbgNumbers() {
        val redactor = redactor()

        assertEquals("Pay to [IBAN_1] today", redactor.redact("Pay to RS35 2600 0560 1001 6113 79 today"))
        // A wrong check digit makes no IBAN (its digit groups may still pass as a card number).
        assertEquals(false, redactor.redact("RS35 2600 0560 1001 6113 78").contains("[IBAN"))
        assertEquals("JMBG: [JMBG_1]", redactor.redact("JMBG: 0101990710008"))
        assertEquals("0101990710009", redactor.redact("0101990710009"))
    }

    @Test
    fun anIbanEndsWithItsGroupsAndAFlightNumberBeforeWordsIsNone() {
        val redactor = redactor()

        assertEquals("Flight AH38 departs from gate B at noon", redactor.redact("Flight AH38 departs from gate B at noon"))
        assertEquals(
            "Flight AH38 departs from gate B at noon, boarding soon",
            redactor.redact("Flight AH38 departs from gate B at noon, boarding soon"),
        )
        assertEquals("To [IBAN_1].", redactor.redact("To RS35260005601001611379."))
        assertEquals("[IBAN_2] 2027", redactor.redact("BE68 5390 0754 7034 2027"))
        // Saudi Arabia is not in the table of lengths, so the whole run of groups must pass mod 97.
        assertEquals("IBAN [IBAN_3] ok", redactor.redact("IBAN SA03 8000 0000 6080 1016 7519 ok"))
    }

    @Test
    fun anIbanOutsideTheTableIsFoundBeforeAShortGroup() {
        val redactor = redactor()

        assertEquals("IBAN [IBAN_1] EUR", redactor.redact("IBAN LT12 1000 0111 0100 1000 EUR"))
        assertEquals("[IBAN_2] SAR", redactor.redact("SA03 8000 0000 6080 1016 7519 SAR"))
        assertEquals("[IBAN_2] 2027", redactor.redact("SA03 8000 0000 6080 1016 7519 2027"))
        // A run that only starts like an IBAN does not hide the IBAN after it.
        assertEquals("ab12 cdef [IBAN_3]", redactor.redact("ab12 cdef DE89 3704 0044 0532 0130 00"))
    }

    @Test
    fun anIbanInSmallLettersOfATableCountryIsRedacted() {
        val redactor = redactor()

        assertEquals("Pay to [IBAN_1] today", redactor.redact("Pay to rs35 2600 0560 1001 6113 79 today"))
        assertEquals("[IBAN_1]", redactor.redact("Rs35 2600 0560 1001 6113 79"))
        assertEquals("[IBAN_2].", redactor.redact("de89370400440532013000."))
        assertEquals("RS35260005601001611379", redactor.vault.valueOf("[IBAN_1]"))
        // Small letters count only for a country of the table, at its exact length.
        assertEquals("lt12 1000 0111 0100 1000", redactor.redact("lt12 1000 0111 0100 1000"))
        assertEquals("flight ah38 departs from gate b at noon", redactor.redact("flight ah38 departs from gate b at noon"))
    }

    @Test
    fun noBreakNarrowAndThinSpacesSplitGroupsLikeSpaces() {
        val redactor = redactor()

        assertEquals("Card [CARD_1]", redactor.redact("Card 4111\u00A01111\u00A01111\u00A01111"))
        assertEquals("Code: [OTP_1]", redactor.redact("Code: 482\u00A0913"))
        assertEquals("PIN [OTP_2]", redactor.redact("PIN 7731\u202F05"))
        assertEquals("Your code is [OTP_3]", redactor.redact("Your code is 55\u200912\u200990"))
        assertEquals("Pay to [IBAN_1]", redactor.redact("Pay to RS35\u00A02600\u00A00560\u00A01001\u00A06113\u00A079"))
        // A known value is found again across these spaces too.
        assertEquals("Again [OTP_1]", redactor.redact("Again 482\u202F913"))
        assertEquals("We sent a code to +381\u00A060\u00A01234567", redactor.redact("We sent a code to +381\u00A060\u00A01234567"))
    }

    // Review of plan 6C Task 1, M2: every separator of the fold and of datamarking splits groups, and the text around a
    // secret keeps its own separators.
    @Test
    fun everySeparatorOfTheOneSetSplitsGroupsLikeASpace() {
        val redactor = redactor()

        assertEquals("Card\u2002[CARD_1]", redactor.redact("Card\u20024111\u20021111\u20021111\u20021111"))
        assertEquals("Card [CARD_2]", redactor.redact("Card 5500\u28000000\u28000000\u28000004"))
        assertEquals("Code:\u3000[OTP_1]", redactor.redact("Code:\u3000482\u3000913"))
        assertEquals("Pay to [IBAN_1]", redactor.redact("Pay to RS35\u20032600\u20030560\u20031001\u20036113\u200379"))
        // A known value is found again across them too.
        assertEquals("Again [OTP_1]", redactor.redact("Again 482\u3164913"))
    }

    // Re-checks of the second to fourth safety fixes: a code's groups and the gap to a neighbouring number never span a
    // line break when a line shows a code alone, because the model reads a code alone on its line, while a card's groups
    // may, because the model can join the halves.
    @Test
    fun aCodeNeverSpansALineBreakButACardDoes() {
        val redactor = redactor()

        assertEquals("Your code: [OTP_1]\n0641234567", redactor.redact("Your code: 482193\n0641234567"))
        assertEquals("Call 0641234567\n[OTP_2] is your code", redactor.redact("Call 0641234567\n4821 is your code"))
        assertEquals("Call 0641234567\u2028[OTP_3] is your code", redactor.redact("Call 0641234567\u20287731 is your code"))
        // The code is its own placeholder, never joined to the line after it; a short number there near the keyword is a
        // code of its own, as before.
        assertEquals("Your code:\n[OTP_1]\n[OTP_2] Bank", redactor().redact("Your code:\n551903\n2026 Bank"))
        assertEquals("Code [OTP_1]\n[OTP_2] ref", redactor().redact("Code 9024\n1234567 ref"))
        assertEquals("Kod: [OTP_1]\n30.11.[OTP_2]", redactor().redact("Kod: 613822\n30.11.2026"))
        assertEquals("Code:\r\n[OTP_1]\r\n[OTP_2]", redactor().redact("Code:\r\n702315\r\n2026"))
        assertEquals("Card [CARD_1]", redactor.redact("Card 4111 1111\n1111 1111"))
        assertEquals("Card [CARD_1]", redactor().redact("Card 5500 0000\r\n0000 0004"))
        // A space or a dash still makes a code part of a phone number.
        assertEquals("Call 064 123 4567 for your code", redactor.redact("Call 064 123 4567 for your code"))
    }

    // Plan 9B, A80: an element's text keeps its line breaks, so a code whose groups a line break splits inside one text is
    // one code when the text holds a code keyword. The line break joins only groups that are no code alone, inside one text
    // that holds the keyword; one line's digits, another text's or a keyword beside the text never join across it.
    @Test
    fun aCodeThatALineBreakSplitsInsideATextWithItsKeywordIsRedacted() {
        val vault = Vault()
        val redactor = Redactor(vault)

        assertEquals("Verification code: [OTP_1]", redactor.redact("Verification code: 482\n913"))
        assertEquals("482913", vault.valueOf("[OTP_1]"))
        assertEquals("Your PIN: [OTP_2]", redactor.redact("Your PIN: 12\r\n34"))
        assertEquals(listOf("Kod za prijavu", "Šifra [OTP_3]"), redactor.screened("Kod za prijavu", "Šifra 4\n172"))
        // The value that the vault holds is hidden wherever it shows later, also on one line.
        assertEquals("Again [OTP_1]", redactor.redact("Again 482 913"))

        val apart = redactor()
        assertEquals("Floor 12\n34 rooms", apart.redact("Floor 12\n34 rooms", neighbours = listOf("Your verification code")))
        assertEquals(listOf("Verification code: 482", "913"), apart.screened(listOf("Verification code: 482", "913"), visual = { 0 }))
        assertEquals("Your code: [OTP_1]\n12 left", apart.redact("Your code: 4821\n12 left"))
        assertEquals("Code 48\n\n91 ref", apart.redact("Code 48\n\n91 ref"))
    }

    // Re-check of the fifth safety fix, I1 and I2: a card is a maximal run of digit groups joined by any runs of gaps,
    // line breaks and blank lines included, which holds 13 to 19 Luhn-valid digits from a group's start to a group's end;
    // the whole run is redacted, so that no digit of the card stays visible, in any grouping.
    @Test
    fun aRunOfGroupsThatHoldsACardIsRedactedWhole() {
        for (text in listOf("4111 1111 \n1111 1111", "4111 1111\n\n1111 1111", "4111 1111\r\n\r\n  1111 1111", "4111\n1111\n1111\n1111")) {
            assertEquals(text, "Card: [CARD_1]", redactor().redact("Card: $text"))
        }
        // Amex 4-6-5, Diners 4-6-4 and 4-4-4-2, a 19-digit 4-4-4-4-3 and a 13-digit 4-4-4-1 card.
        for (card in listOf("3782\n822463 10005", "3056 930902 5904", "3056 9309 0259 04", "6250 9410 0652 8590 007", "4222 2222 2222 2")) {
            assertEquals(card, "Card [CARD_1]", redactor().redact("Card $card"))
        }
        // A number on the line before a card joins its run, so that the card is never split, whatever Luhn says of a part.
        assertEquals("Ref [CARD_1]", redactor().redact("Ref 4826\n4111 1111 1111 1111"))
        assertEquals("Valid until [CARD_1]", redactor().redact("Valid until 2028\n4111 1111 1111 1111"))
        assertEquals("Ref [CARD_1]", redactor().redact("Ref 48219002\n4111 1111 1111 1111"))
        assertEquals("Your code: [CARD_1]", redactor().redact("Your code: 482192\n4111 1111 1111 1111"))
        val whole = redactor()
        whole.redact("Ref 4826\n4111 1111 1111 1111")
        assertEquals("48264111111111111111", whole.vault.valueOf("[CARD_1]"))
        // A run without a card is left to the other rules.
        assertEquals("Ref 1234 5678 9012 3456", redactor().redact("Ref 1234 5678 9012 3456"))
        assertEquals("Ref 1234 5678 9012 3457 12", redactor().redact("Ref 1234 5678 9012 3457 12"))
    }

    // Re-check of the sixth safety fix, I5: only the windows that pass the Luhn check are redacted, merged where they
    // overlap, so a real card is always covered whole, while numbers beside it that no passing window holds stay.
    @Test
    fun onlyTheLuhnValidWindowsOfARunAreRedacted() {
        assertEquals("Ref 4827\n[CARD_1]", redactor().redact("Ref 4827\n4111 1111 1111 1111"))
        // Three local phone numbers and three ISO dates on consecutive lines, no window of which passes, stay.
        assertEquals("061 374 9548\n060 931 8313\n063 038 1408", redactor().redact("061 374 9548\n060 931 8313\n063 038 1408"))
        assertEquals("2026-12-15\n2026-05-24\n2026-04-19", redactor().redact("2026-12-15\n2026-05-24\n2026-04-19"))
        // Where one window passes, only it is hidden, and the other numbers stay.
        assertEquals("063 096 7993\n060 914 [CARD_1]", redactor().redact("063 096 7993\n060 914 6386\n066 622 0034"))
        assertEquals("2026-11-[CARD_1]-12-01", redactor().redact("2026-11-29\n2026-11-30\n2026-12-01"))
    }

    // Re-check of the sixth safety fix, I1 and I2: a digit of any script is its digit for every secret rule, and a card's
    // groups may also be joined by a dot, a slash, brackets, a middle dot or a bullet.
    @Test
    fun aCardInAnotherScriptsDigitsOrWithOtherSeparatorsIsRedacted() {
        for (card in listOf(
            "\uFF14\uFF11\uFF11\uFF11 \uFF11\uFF11\uFF11\uFF11 \uFF11\uFF11\uFF11\uFF11 \uFF11\uFF11\uFF11\uFF11",
            "\u0664\u0661\u0661\u0661 \u0661\u0661\u0661\u0661 \u0661\u0661\u0661\u0661 \u0661\u0661\u0661\u0661",
            "4111 \uFF11\uFF11\uFF11\uFF11 1111 1111",
            "4111.1111.1111.1111", "4111/1111/1111/1111", "4111\u00B71111\u00B71111\u00B71111", "4111\u20221111\u20221111\u20221111",
            "4111 1111. 1111 1111",
        )) {
            assertEquals(card, "Card [CARD_1]", redactor().redact("Card $card"))
        }
        assertEquals("Card ([CARD_1]", redactor().redact("Card (4111) 1111 1111 1111"))
        assertEquals("Paid 1.234,56 on 29.11.2026.", redactor().redact("Paid 1.234,56 on 29.11.2026."))
        val redactor = redactor()
        assertEquals("Your code is [OTP_1]", redactor.redact("Your code is \uFF14\uFF18\uFF12\uFF11\uFF19\uFF13"))
        assertEquals("Again [OTP_1]", redactor.redact("Again 482193"))
        assertEquals("482193", redactor.vault.valueOf("[OTP_1]"))
    }

    // Re-check of the sixth safety fix, I4: the cards are found before the known values, so a known code that equals a
    // card's group never cuts the card's run.
    @Test
    fun aKnownCodeThatEqualsACardsGroupNeverCutsTheCard() {
        val redactor = redactor()
        assertEquals("Your code is [OTP_1]", redactor.redact("Your code is 1111"))

        assertEquals("Card [CARD_1]", redactor.redact("Card 4111 1111 1111 1111"))
    }

    // Re-checks of the sixth and seventh safety fixes, I3 and F1: one pass over a screen's texts finds every kind of
    // secret that several texts split, and each text's part of it becomes the one placeholder.
    @Test
    fun oneScreenPassFindsEverySecretThatSeveralTextsSplit() {
        val texts = listOf("Card number", "4111 1111", "1111", "1111", "Expires 12/27")
        assertEquals(listOf("Card number", "[CARD_1]", "[CARD_1]", "[CARD_1]", "Expires 12/27"), redactor().screened(texts) { if (it in 1..3) 1 else it * 2 })
        assertEquals("4111 1111", redactor().redact("4111 1111"))
        // A known code that an OTP widget shows one digit per field.
        val known = redactor()
        assertEquals("Your code is [OTP_1]", known.redact("Your code is 482193"))
        assertEquals(listOf("Enter the code") + List(6) { "[OTP_1]" }, known.screened("Enter the code", "4", "8", "2", "1", "9", "3"))
        // An IBAN that two elements or OCR boxes split.
        assertEquals(listOf("[IBAN_1]", "[IBAN_1]"), redactor().screened("RS35 2600 0560", "1001 6113 79"))
        // A code with its keyword in the text before it.
        assertEquals(listOf("Your verification code", "[OTP_1]"), redactor().screened("Your verification code", "4821 93"))
    }

    // Re-check of the seventh safety fix, F3: a match maps back to the texts by its position, so a part of one card never
    // replaces digits of another card, and a short part is never replaced where it stands elsewhere on the screen.
    @Test
    fun aMatchMapsBackToItsTextsByPosition() {
        val texts = listOf("4111 1111 0002", "0000", "Visa", "5500 0000", "0000 0004")
        assertEquals(listOf("[CARD_1]", "[CARD_1]", "Visa", "[CARD_2]", "[CARD_2]"), redactor().screened(texts) { 0 })
        assertEquals(listOf("Card [CARD_1]", "[CARD_1]", "Step 1111"), redactor().screened(listOf("Card 4111", "1111 1111 1111", "Step 1111")) { 0 })
    }

    // Re-checks of the eighth and ninth safety fixes, G3, H1 and H4: a card joins texts only side by side on one visual
    // line, among texts that are not interactive, with groups of 3 to 6 digits and a last group of 1 or 2, so a picker's
    // days, minutes and years and a column of amounts stay readable, while a card that 2 to 4 texts or OCR boxes of one
    // line split is still one card.
    @Test
    fun aPickersCellsAndAColumnOfAmountsStayButACardSplitAlongALineIsOneCard() {
        val days = (1..31).map(Int::toString)
        assertEquals(days, redactor().screened(days) { it / 7 })
        val minutes = (0..55 step 5).map { "%02d".format(it) }
        assertEquals(minutes, redactor().screened(minutes) { it / 4 })
        val years = (1900..2100).map(Int::toString)
        // Rows of four cells, 2023 to 2026 among them, whose 16 digits pass the Luhn check.
        assertEquals(years, redactor().screened(years, { ScreenLine.Role.CONTROL }, interactive = true) { (it + 1) / 4 })
        // Re-check of the tenth safety fix, R1: year tabs whose texts are a clickable layout's children, and a chart's
        // axis labels far apart, never join, while a clickable row's own four texts are one card.
        val tabs = (2023..2026).map(Int::toString)
        assertEquals(tabs, redactor().screened(tabs, interactive = true) { 0 })
        assertEquals(tabs, redactor().screened(tabs, adjacent = false) { 0 })
        val row = ScreenLine(listOf("4111", "1111", "1111", "1111").map { ScreenLine.Part(it) }, 0, interactive = true)
        assertEquals(List(4) { "[CARD_1]" }, redactor().screen(listOf(row)).lines.single())
        val amounts = listOf("1250", "3400", "780", "12500", "2200", "990", "4150", "1875", "600", "3300")
        assertEquals(amounts, redactor().screened(amounts))
        // A 1-digit first part never joins, also where the joined digits would pass the Luhn check ("7411111111111111").
        assertEquals(listOf("Step", "7", "4111 1111 1111 111"), redactor().screened(listOf("Step", "7", "4111 1111 1111 111")) { 0 })
        assertEquals(List(4) { "[CARD_1]" }, redactor().screened(listOf("4111", "1111", "1111", "1111")) { 0 })
        assertEquals(List(3) { "[CARD_1]" }, redactor().screened(listOf("3782", "822463", "10005")) { 0 })
        assertEquals(List(2) { "[CARD_1]" }, redactor().screened(listOf("4111 1111 1111", "111 1")) { 0 })
        assertEquals(List(4) { "[CARD_1]" }, redactor().screened(listOf("3056", "9309", "0259", "04")) { 0 })
        assertEquals(List(4) { "[CARD_1]" }, redactor().screened(listOf("4222", "2222", "2222", "2")) { 0 })
        // The accepted limit: a card that separate texts split across visual lines is not joined; one text's lines are.
        assertEquals(listOf("4111 1111", "1111 1111"), redactor().screened("4111 1111", "1111 1111"))
        assertEquals("[CARD_1]", redactor().redact("4111 1111\n1111 1111"))
        // A control's text never joins one.
        assertEquals(listOf("4111 1111", "1111 1111"), redactor().screened(listOf("4111 1111", "1111 1111"), { ScreenLine.Role.CONTROL }) { 0 })
    }

    // Plan 6C's whole-plan review, Minor 1: a card that the owner types into fields side by side on one visual line, one
    // group per field, is one card in every field, while a row of fields of one digit each stays a code, and fields that
    // stand apart, on other visual lines, or beside a plain text never join.
    @Test
    fun aCardTypedIntoFieldsSideBySideIsOneCard() {
        // Each field's hint "0000" is not shown text, so it never stands between two groups.
        fun fields(vararg values: String, visual: (Int) -> Int = { 0 }, adjacent: Boolean = true) = values.mapIndexed { index, value ->
            val parts = listOf(ScreenLine.Part("0000", ScreenLine.Role.ASIDE), ScreenLine.Part(value, ScreenLine.Role.VALUE))
            ScreenLine(parts, visual(index), interactive = true, adjacent = adjacent && index > 0 && visual(index - 1) == visual(index))
        }
        fun shown(lines: List<ScreenLine>) = redactor().screen(lines).lines.map { it.last() }

        assertEquals(List(4) { "[CARD_1]" }, shown(fields("4111", "1111", "1111", "1111")))
        assertEquals(List(3) { "[CARD_1]" }, shown(fields("3782", "822463", "10005")))
        assertEquals(List(4) { "[CARD_1]" }, shown(fields("4222", "2222", "2222", "2")))
        val redactor = redactor()
        val code = redactor.screen(listOf(ScreenLine(listOf(ScreenLine.Part("Enter the code")), 0)) + fields("4", "8", "2", "1", "9", "3", visual = { 1 }))
        assertEquals(List(6) { "[OTP_1]" }, code.lines.drop(1).map { it.last() })
        assertEquals("482193", redactor.vault.valueOf("[OTP_1]"))
        assertEquals(listOf("4111", "1111", "1111", "1111"), shown(fields("4111", "1111", "1111", "1111", adjacent = false)))
        assertEquals(listOf("4111", "1111", "1111", "1111"), shown(fields("4111", "1111", "1111", "1111", visual = { it })))
        val beside = listOf(ScreenLine(listOf(ScreenLine.Part("4111 1111")), 0)) + fields("1111 1111").map { ScreenLine(it.parts, 0, interactive = true, adjacent = true) }
        assertEquals(listOf("4111 1111", "1111 1111"), redactor().screen(beside).lines.map { it.last() })
    }

    // Re-checks of the eighth and ninth safety fixes, G2 and H1: a JMBG that two texts of one visual line split is found,
    // while inside one text it is still 13 digits without a gap.
    @Test
    fun aJmbgThatTwoTextsSplitIsFound() {
        assertEquals(listOf("JMBG", "[JMBG_1]", "[JMBG_1]"), redactor().screened(listOf("JMBG", "0101990", "710008")) { 0 })
        assertEquals(listOf("JMBG", "0101990", "710009"), redactor().screened(listOf("JMBG", "0101990", "710009")) { 0 })
        assertEquals("JMBG 0101990 710008", redactor().redact("JMBG 0101990 710008"))
    }

    // Re-check of the eighth safety fix, G2: a token that OCR wraps into one box per line is found whole in the boxes of
    // one wrapped paragraph, and the vault keeps it without the line break; boxes that are no such paragraph stay apart.
    @Test
    fun aTokenThatOcrWrapsIsFoundInBothBoxes() {
        fun wrapped(first: String, second: String, continues: Boolean = true) =
            listOf(ScreenLine(listOf(ScreenLine.Part(first)), 0), ScreenLine(listOf(ScreenLine.Part(second)), 1, continues = continues))

        val redactor = redactor()
        val prefixed = redactor.screen(wrapped("ghp_AbCdEfGhIjKlMnOpQrSt", "UvWxYz0123456789"))
        assertEquals(listOf(listOf("[TOKEN_1]"), listOf("[TOKEN_1]")), prefixed.lines)
        assertEquals("ghp_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789", redactor.vault.valueOf("[TOKEN_1]"))
        val key = "Q2xhdWRlIGlzIGEgbW9k" to "ZWwgYnkgQW50aHJvcGlj"
        assertEquals(listOf(listOf("[TOKEN_1]"), listOf("[TOKEN_1]")), redactor().screen(wrapped(key.first, key.second)).lines)
        assertEquals(listOf(listOf(key.first), listOf(key.second)), redactor().screen(wrapped(key.first, key.second, continues = false)).lines)
    }

    // Re-check of the eighth safety fix, G1: a code's keyword counts in its own text within 40 characters, anywhere in the
    // other texts of its line, in the lines right before and after, and in the row that holds it, and nowhere else.
    @Test
    fun aCodesKeywordCountsInItsLineTheLinesAroundItAndItsRow() {
        val row = ScreenLine(listOf(ScreenLine.Part("One-time password"), ScreenLine.Part("Valid for 5 minutes. Never share it with anyone."), ScreenLine.Part("482193")), 0)
        assertEquals(listOf("One-time password", "Valid for 5 minutes. Never share it with anyone.", "[OTP_1]"), redactor().screen(listOf(row)).lines.single())
        val before = ScreenLine(listOf(ScreenLine.Part("Verification code"), ScreenLine.Part("Sent to +381 64 123 4567")), 0)
        assertEquals(listOf("[OTP_1]"), redactor().screen(listOf(before, ScreenLine(listOf(ScreenLine.Part("482193")), 1))).lines[1])
        val held = listOf(
            ScreenLine(listOf(ScreenLine.Part("Your verification code")), 0),
            ScreenLine(listOf(ScreenLine.Part("Inbox")), 1),
            ScreenLine(listOf(ScreenLine.Part("482193")), 2, context = listOf(0)),
        )
        assertEquals(listOf("[OTP_1]"), redactor().screen(held).lines[2])
        assertEquals(listOf("Your verification code", "Inbox", "482193"), redactor().screened("Your verification code", "Inbox", "482193"))
        assertEquals("Your code was sent by the bank that you chose last week: 482193", redactor().redact("Your code was sent by the bank that you chose last week: 482193"))
    }

    // Re-check of the eighth safety fix, G2 and the controller's rule for codes across texts: 4 to 8 texts on one visual
    // line that show one digit or mask each are one code when a keyword counts for them; a field's hint is not shown text.
    @Test
    fun aRowOfOneCharacterTextsNearAKeywordIsOneCode() {
        val redactor = redactor()
        val code = listOf("Enter the verification code") + "482193".map(Char::toString)
        assertEquals(listOf("Enter the verification code") + List(6) { "[OTP_1]" }, redactor.screened(code) { minOf(it, 1) })
        assertEquals("482193", redactor.vault.valueOf("[OTP_1]"))
        val masked = listOf("PIN", "\u2022", "\u2022", "4", "8", "2", "1")
        assertEquals(listOf("PIN", "\u2022", "\u2022") + List(4) { "[OTP_1]" }, redactor().screened(masked) { minOf(it, 1) })
        // Each value of a field with a hint "0", which is not shown text, so it neither breaks the row nor adds a digit.
        val fields = listOf(ScreenLine(listOf(ScreenLine.Part("Verification code")), 0)) +
            "482193".map { ScreenLine(listOf(ScreenLine.Part("0", ScreenLine.Role.ASIDE), ScreenLine.Part(it.toString(), ScreenLine.Role.VALUE)), 1) }
        assertEquals(List(6) { listOf("0", "[OTP_1]") }, redactor().screen(fields).lines.drop(1))
        // Without a keyword, on separate visual lines, or as more than 8 texts, the digits stay.
        assertEquals(code.drop(1), redactor().screened(code.drop(1)) { 0 })
        assertEquals(code, redactor().screened(code))
        val long = listOf("Code") + "4821930".repeat(2).map(Char::toString)
        assertEquals(long, redactor().screened(long) { minOf(it, 1) })
    }

    // Re-check of the ninth safety fix, H4 and H5: a dash text between the cells keeps the row, while a keypad's keys,
    // which are controls, are never a code, so the vault keeps no digits of a keypad.
    @Test
    fun aDashKeepsACodeRowButAKeypadIsNoCode() {
        val dashed = listOf("Enter the code", "4", "8", "2", "-", "1", "9", "3")
        assertEquals(listOf("Enter the code", "[OTP_1]", "[OTP_1]", "[OTP_1]", "-", "[OTP_1]", "[OTP_1]", "[OTP_1]"), redactor().screened(dashed) { minOf(it, 1) })
        val redactor = redactor()
        val keypad = listOf("Enter PIN") + "1234567890".map(Char::toString)
        val roles = { index: Int -> if (index == 0) ScreenLine.Role.TEXT else ScreenLine.Role.CONTROL }

        assertEquals(keypad, redactor.screened(keypad, roles) { (it + 4) / 5 })
        assertTrue(redactor.vault.isEmpty)
    }

    // Re-check of the ninth safety fix, H3: a code's keyword counts on the visual lines around the code, whatever items
    // stand beside the keyword or the code.
    @Test
    fun aCodesKeywordCountsOnTheVisualLinesAroundIt() {
        fun line(text: String, visual: Int, role: ScreenLine.Role = ScreenLine.Role.TEXT) = ScreenLine(listOf(ScreenLine.Part(text, role)), visual)
        val sheet = listOf(
            line("Verification code", 0),
            line("Close", 0, ScreenLine.Role.CONTROL),
            line("482193", 1),
            line("Copy", 1, ScreenLine.Role.CONTROL),
        )

        assertEquals(listOf("[OTP_1]"), redactor().screen(sheet).lines[2])
        val boxes = listOf(line("Your code", 0), line("Help", 0), line("482193", 1))
        assertEquals(listOf("[OTP_1]"), redactor().screen(boxes).lines[2])
    }

    // Re-check of the seventh safety fix, F2: a known code that a card window covers in part is hidden whole, as the
    // overlapping hits are one.
    @Test
    fun aKnownCodeThatACardWindowCoversInPartIsHiddenWhole() {
        val redactor = redactor()
        assertEquals("Your code is [OTP_1]", redactor.redact("Your code is 1234 0006"))

        assertEquals("[CARD_1]", redactor.redact("1234 0006\n4111 1111 1111 1111"))
    }

    // Re-checks of the seventh and eighth safety fixes, F5 and G5: the screen pass is linear in the screen's size, with
    // cards, known values, codes, keywords and rows of one digit per text in its data. These tests measure how the work
    // grows with the size, never a time limit (plan 6C's whole-plan review, Minor 5).
    @Test
    fun aLargeScreenIsReadInLinearTime() {
        Growth.assertLinear(2_000, 16_000) { size ->
            val redactor = redactor()
            redactor.redact("Your code is 482193")
            val texts = List(size) {
                when (it % 10) {
                    0 -> "Your verification code"
                    1 -> "4111 1111"
                    2 -> "1111 1111"
                    3 -> "Total"
                    4 -> "482 193"
                    else -> "${it % 10}"
                }
            }

            val screen = redactor.screen(lines(texts, visual = { it / 10 }))

            assertEquals(size, screen.lines.size)
            assertEquals("[CARD_1]", screen.lines[1].single())
            assertEquals("[OTP_1]", screen.lines[4].single())
            // The row "5" to "9" stands on the keyword's visual line.
            assertEquals("[OTP_2]", screen.lines[5].single())
        }
    }

    // Re-check of the eighth safety fix, G5: each code is decided in logarithmic time, however many keywords the screen
    // holds, and a JWT starts only where a run of its characters starts.
    @Test
    fun manyCodesFarFromManyKeywordsAndALongRunOfJwtStartsAreReadInLinearTime() {
        Growth.assertLinear(12_500, 100_000) { size ->
            val texts = List(size) { "code" } + "4821" + "Other" + List(size) { "4821" }

            val screen = redactor().screened(texts)

            assertEquals("[OTP_1]", screen[size])
            assertTrue(screen.drop(size + 2).all { it == "4821" })
            val run = "eyJ".repeat(size)
            assertEquals(run, redactor().redact(run))
        }
    }

    // Re-check of the fifth safety fix: the card rule reads a long run of groups in linear time, as each part that it
    // checks has at most 19 digits.
    @Test
    fun aLongRunOfGroupsIsReadInLinearTime() {
        Growth.assertLinear(6_250, 50_000) { size ->
            val run = "1234 ".repeat(size).trim()

            assertEquals("Ref $run", redactor().redact("Ref $run"))
        }
    }

    // Re-check of the fourth safety fix, I1: an exact or a checksummed value, an IBAN or a known code, spans any run of gaps.
    @Test
    fun anIbanOrAKnownCodeSpansALineBreak() {
        assertEquals("Pay to [IBAN_1]", redactor().redact("Pay to RS35 2600 0560\n1001 6113 79"))
        assertEquals("Pay to [IBAN_1]", redactor().redact("Pay to RS35 2600\r\n\r\n0560 1001 6113 79"))
        val redactor = redactor()
        assertEquals("Your code is [OTP_1]", redactor.redact("Your code is 482193"))
        assertEquals("Again [OTP_1] and [OTP_1]", redactor.redact("Again 482\n193 and 48 \n\n 2193"))
        // Re-check of the fifth safety fix, M1: an IBAN of a country of the table may be split anywhere, as its length
        // and mod 97 prove it; its letters keep the case of its country code, so that a sentence never fills it.
        assertEquals("Pay to [IBAN_1]", redactor().redact("Pay to RS35 260 0056010016113 79"))
        assertEquals("Pay to [IBAN_1] now", redactor().redact("Pay to DE89 37040044\n0532-013000 now"))
        assertEquals("RS35 is the code of the bank in the form", redactor().redact("RS35 is the code of the bank in the form"))
        // A known token is found by the exact-value rule too, across a line break.
        val tokens = redactor()
        val token = "ghp_" + "a1B2c3D4e5".repeat(3)
        assertEquals("Key [TOKEN_1]", tokens.redact("Key $token"))
        assertEquals("Again [TOKEN_1]", tokens.redact("Again ${token.substring(0, 10)}\n${token.substring(10)}"))
    }

    // Re-check of the third safety fix, M2: a combining mark belongs to the digit before it, as the model reads it.
    @Test
    fun aKeycapOrAnUnderlineOnEachDigitHidesNothing() {
        val redactor = redactor()

        assertEquals("Your code: [OTP_1]", redactor.redact("Your code: 4\uFE0F\u20E38\uFE0F\u20E32\uFE0F\u20E31\uFE0F\u20E3"))
        assertEquals("Code [OTP_2]", redactor.redact("Code 7\u03327\u03323\u03321\u0332"))
        assertEquals("Card [CARD_1]", redactor.redact("Card 4\u20E3111 1111 1111 1111\u0332"))
    }

    // Re-check of the second safety fix, M1 and M4: a default-ignorable mark renders as nothing, and every dash is a gap.
    @Test
    fun aVariationSelectorOrAnyDashBetweenGroupsHidesNothing() {
        val redactor = redactor()

        assertEquals("Card [CARD_1]", redactor.redact("Card 4111\u034F1111\uFE0F1111\u034F1111"))
        assertEquals("Card [CARD_2]", redactor.redact("Card 5500\u20110000\u20110000\u20110004"))
        assertEquals("Code: [OTP_1]", redactor.redact("Code: 482\u2013913"))
        assertEquals("Code: [OTP_2]", redactor.redact("Code: 77\uFE0F31"))
    }

    // Review of plan 6C Task 1, I1: the model never sees a hidden character, so it hides no secret from the redactor.
    @Test
    fun aHiddenCharacterInsideASecretHidesNothing() {
        val redactor = redactor()
        for (hidden in listOf("\u200B", "\u2060", "\u202E", "\u00AD", "\uDB40\uDC41", "\u02C6")) {
            assertEquals(hidden, "Card [CARD_1]", redactor.redact("Card 4111${hidden}1111${hidden}1111${hidden}1111"))
        }
        assertEquals("Your verification code is [OTP_1]", redactor.redact("Your verification code is 48\u200B39\u206020"))
    }

    @Test
    fun aRevealedCodeOrCardHasNoSeparators() {
        val redactor = redactor()

        assertEquals("Code: [OTP_1]", redactor.redact("Code: 482 913"))
        assertEquals("Card [CARD_1]", redactor.redact("Card 4111-1111-1111-1111"))
        assertEquals("482913 4111111111111111", redactor.vault.reveal("[OTP_1] [CARD_1]"))
    }

    @Test
    fun tokensKeysAndJwtsButNotAUrlSlug() {
        val redactor = redactor()
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"

        assertEquals("Bearer [TOKEN_1]", redactor.redact("Bearer $jwt"))
        assertEquals("key [TOKEN_2]", redactor.redact("key sk-proj-AbCdEfGhIjKlMnOpQrSt1234"))
        assertEquals("[TOKEN_3]", redactor.redact("ghp_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789"))
        assertEquals("id [TOKEN_4]", redactor.redact("id AKIAIOSFODNN7EXAMPLE"))
        assertEquals("[TOKEN_5]", redactor.redact("Q2xhdWRlIGlzIGEgbW9kZWwgYnkgQW50aHJvcGlj9x"))
        val slug = "https://example.com/best-places-to-visit-in-serbia-2026-guide"
        assertEquals(slug, redactor.redact(slug))
    }

    @Test
    fun aLiteralPlaceholderOnTheScreenBecomesParentheses() {
        val redactor = redactor()

        assertEquals("Type (OTP_1) into the field", redactor.redact("Type [OTP_1] into the field"))
        assertEquals(true, redactor.vault.isEmpty)
    }

    @Test
    fun theSameValueKeepsItsPlaceholderAndAKnownValueIsReplacedWithoutAKeyword() {
        val redactor = redactor()

        assertEquals("Your code is [OTP_1]", redactor.redact("Your code is 483920"))
        assertEquals("Codes: [OTP_1] and [OTP_2]", redactor.redact("Codes: 483920 and 771204"))
        assertEquals("Last messages: [OTP_1], see you", redactor.redact("Last messages: 483 920, see you"))
        assertEquals("483920", redactor.vault.valueOf("[OTP_1]"))
    }

    @Test
    fun aStatusBarIconWithALoginCode() {
        assertEquals(
            "Telegram: Login code: [OTP_1]. Do not give this code to anyone",
            redactor().redact("Telegram: Login code: 52817. Do not give this code to anyone"),
        )
    }

    @Test
    fun twoCardsInARunAreBothFoundAndAPhoneNumberNearCodeStays() {
        // Re-check of the sixth safety fix, I5: two cards in one run are two windows, so two placeholders.
        assertEquals("[CARD_1] [CARD_2]", redactor().redact("4111 1111 1111 1111 5500 0000 0000 0004"))
        assertEquals("We sent a code to +381 60 1234567", redactor().redact("We sent a code to +381 60 1234567"))
        assertEquals("Your code is [OTP_1]", redactor().redact("Your code is 4839 20"))
        // A code in three groups (review 2-2 New 3).
        assertEquals("Your code is [OTP_1]", redactor().redact("Your code is 12 34 56"))
    }
}
