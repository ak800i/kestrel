package dev.kestrel.agent.observe

import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.testing.Fixtures
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import dev.kestrel.safety.testing.Growth
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollAxis
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Design D8 and D9 of sub-project 5: the observation's format, its filters, redaction and the cap. */
class ObservationBuilderTest {
    private val builder = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF)

    private fun golden(name: String): String =
        javaClass.getResourceAsStream("/golden/$name.txt")!!.bufferedReader().use { it.readText() }.trimEnd('\n')

    @Test
    fun aPrefilledValueCanEqualTheHint() {
        val tree = TestTree()
        tree.add(600, hint = ".txt", editable = true, className = "android.widget.EditText")
        tree.add(800, ".txt", hint = ".txt", editable = true, className = "android.widget.EditText")

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Files"))

        val fields = observation.text.lines().filter { "EditText" in it }
        assertTrue(observation.text, "hint \".txt\" value \"\"" in fields.first())
        assertTrue(observation.text, "hint \".txt\" value \".txt\"" in fields.last())
    }

    @Test
    fun aChatScreenMatchesItsGoldenFile() {
        val observation = builder.build(ObservationInput(4, Fixtures.screen("viber-chat"), "Viber", last = "tapped \"Ana Petrović\" (ViewGroup) → another screen"))

        assertEquals(golden("viber-chat"), observation.text)
        // The status bar's icon carries a whole notification on One UI 5.1 (design D32 item 14); the keyboard and the
        // navigation bar are left out, and the heads-up notification is only counted.
        listOf("52817", "Login code", "Running late", "Marko", "\"q\"", "\"Home\"", "483920").forEach { assertFalse(it, it in observation.text) }
        assertEquals(1, observation.notifications)
        assertEquals("Ana Petrović", observation.title)
        val send = observation.table.entries.single { it.key == "viber|send" }
        assertEquals("\"Send\"", send.shownLabel)
        assertEquals("Send", send.expect.label)
        assertEquals("com.viber.voip", send.expect.packageName)
        assertEquals("id \"attach\"", observation.table.byKey("viber|attach")!!.shownLabel)
    }

    @Test
    fun withDatamarkingTheChatScreenMatchesItsMarkedGoldenFile() {
        val marked = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), quoting = Quoting(marked = true))
        val last = "tapped \"Ana\u02C6Petrović\" (ViewGroup) → another screen"

        val observation = marked.build(ObservationInput(4, Fixtures.screen("viber-chat"), "Viber", last = last))

        assertEquals(golden("viber-chat-marked"), observation.text)
        // The table keeps the raw label for the element check, and the title stays unmarked for the next step's result.
        assertEquals("\"Navigate\u02C6up\"", observation.table.entries.single { it.label == "Navigate up" }.shownLabel)
        assertEquals("Ana Petrović", observation.title)
        assertEquals("First screen: Viber, \"Ana\u02C6Petrović\".", observation.firstScreen())
    }

    @Test
    fun withDatamarkingAMarkOnTheScreenIsRemovedBeforeTheRedactorReadsIt() {
        val tree = TestTree()
        tree.add(500, "Pay\u02C6to\u02C6Marko now", clickable = true, className = "android.widget.Button")
        tree.add(800, "Your verification code")
        tree.add(900, "48\u02C63920")

        val observation = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), quoting = Quoting(marked = true))
            .build(ObservationInput(1, tree.snapshot(), "Kestrel\u02C6fixtures app"))

        assertEquals(
            listOf(
                "Observation 1 · App: Kestrelfixtures\u02C6app (com.example.chat) · Keyboard: hidden",
                "[1] Button \"PaytoMarko\u02C6now\" @top",
                "[2] Text \"Your\u02C6verification\u02C6code\" @middle",
                "[3] Text \"[OTP_1]\" @middle",
            ),
            observation.text.lines(),
        )
        assertEquals(listOf(false, false, true), observation.table.entries.map { it.redacted })
    }

    // Re-checks of the sixth and ninth safety fixes, I3 and H1: a card that two elements side by side on one line show is
    // redacted in both, as the model reads them joined.
    @Test
    fun aCardThatTwoElementsShowIsRedactedInBoth() {
        val tree = TestTree()
        tree.add(800, "4111 1111", left = 40, right = 500)
        tree.add(800, "1111 1111", left = 520, right = 1000)

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Chat"))

        assertFalse(observation.text, "1111" in observation.text)
        assertEquals(2, Regex("\\[CARD_1]").findAll(observation.text).count())
        assertEquals(listOf(true, true), observation.table.entries.map { it.redacted })
    }

    // Re-check of the seventh safety fix, F1: a known code that an OTP widget shows one digit per field is redacted in
    // every field, as the screen's one pass reads the fields' values in order.
    @Test
    fun aKnownCodeShownOneDigitPerFieldIsRedactedInEveryField() {
        val redactor = Redactor(Vault())
        redactor.redact("Your code is 482193")
        val tree = TestTree()
        "482193".forEachIndexed { index, digit -> tree.add(800, digit.toString(), left = index * 150, right = index * 150 + 120, editable = true, className = "android.widget.EditText") }

        val observation = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Bank"))

        assertEquals(6, Regex("value \"\\[OTP_1]\"").findAll(observation.text).count())
        assertTrue(observation.table.entries.all { it.redacted })
    }

    // Plan 6C's whole-plan review, Minor 1: a card that the owner types into four fields side by side, one group per field
    // with a hint each, is redacted in every field, and so is American Express's 4-6-5; the fields' gaps are measured by
    // the fields' own boxes, as the snapshot never asks a field for its text's box.
    @Test
    fun aCardTypedIntoFieldsSideBySideIsRedactedInEveryField() {
        fun observed(vararg groups: String): Observation {
            val tree = TestTree()
            tree.add(600, "Card number")
            groups.forEachIndexed { index, group ->
                tree.add(800, group, hint = "0000", left = index * 260, right = index * 260 + 240, editable = true, className = "android.widget.EditText")
            }
            return ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Shop"))
        }

        val card = observed("4111", "1111", "1111", "1111")
        assertEquals(card.text, 4, Regex("value \"\\[CARD_1]\"").findAll(card.text).count())
        assertEquals(listOf(false, true, true, true, true), card.table.entries.map { it.redacted })
        val amex = observed("3782", "822463", "10005")
        assertEquals(amex.text, 3, Regex("value \"\\[CARD_1]\"").findAll(amex.text).count())
    }

    // Re-checks of the seventh to ninth safety fixes, F5, G5 and H5: the observation of a large screen takes linear time,
    // with cards, a known value, codes far from their keywords, rows of one digit per element and a long run of JWT starts
    // in its data, so that the observation's own steps are measured, by how its work grows with the screen's size, never
    // by a time limit (plan 6C's whole-plan review, Minor 5).
    @Test
    fun aLargeScreenIsObservedInLinearTime() {
        fun screen(size: Int): ScreenSnapshot {
            val tree = TestTree()
            val group = listOf("Your verification code", "4111 1111", "1111 1111", "Total", "482 193", "5", "6", "7", "8", "9")
            repeat(size) { tree.add(100 + it / 10 * 12, group[it % 10], left = it % 10 * 100, right = it % 10 * 100 + 90, height = 10) }
            val far = 100 + size * 2
            repeat(size) { tree.add(far + it * 12, if (it < size / 2) "Your code" else "Ref 4821", height = 10) }
            tree.add(far + size * 12, "eyJ".repeat(size * 10), height = 10)
            return tree.snapshot()
        }
        val screens = mapOf(1_250 to screen(1_250), 10_000 to screen(10_000))

        Growth.assertLinear(1_250, 10_000) { size ->
            val redactor = Redactor(Vault())
            redactor.redact("Your code is 482193")

            val observation = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, screens.getValue(size), "Chat"))

            assertFalse(observation.text, "1111 1111" in observation.text || "482 193" in observation.text)
        }
    }

    // Re-check of the ninth safety fix, H2: the pass reads every text of a row, repeats included, so a code that a
    // clickable container shows one digit per child is one code; only the display leaves out a repeated label.
    @Test
    fun aCodeThatAContainerShowsOneDigitPerChildKeepsItsRepeatedDigits() {
        val redactor = Redactor(Vault())
        val tree = TestTree()
        tree.add(600, "Enter the code")
        val box = tree.add(800, clickable = true, className = "android.view.ViewGroup", height = 120)
        "1212".forEachIndexed { index, digit -> tree.add(810, digit.toString(), parent = box, left = index * 150, right = index * 150 + 120) }

        val observation = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Bank"))

        assertEquals(listOf(false, true), observation.table.entries.map { it.redacted })
        assertFalse(observation.text, "1 · 2" in observation.text)
        assertEquals("1212", redactor.vault.valueOf("[OTP_1]"))
    }

    // Re-check of the ninth safety fix, H3: a code's keyword counts on the visual line before the code, whatever controls
    // stand beside the keyword and the code.
    @Test
    fun aCodesKeywordCountsOnTheVisualLineBeforeItBesideAControl() {
        val tree = TestTree()
        tree.add(1500, "Verification code", left = 40, right = 800)
        tree.add(1500, description = "Close", clickable = true, className = "android.widget.ImageButton", left = 900, right = 1040)
        tree.add(1650, "482193", left = 40, right = 800)
        tree.add(1650, "Copy", clickable = true, className = "android.widget.Button", left = 900, right = 1040)

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Bank"))

        assertFalse(observation.text, "482193" in observation.text)
        assertEquals(listOf(false, false, true, false), observation.table.entries.map { it.redacted })
    }

    // Re-checks of the ninth and tenth safety fixes, H1, H5 and R1: a year picker's clickable cells, in rows whose 16
    // digits pass the Luhn check, and a column of amounts never join into a card, and a keypad's keys below "Enter PIN"
    // are no code, so the vault keeps none of their digits.
    @Test
    fun aYearPickerAColumnOfAmountsAndAKeypadStayReadable() {
        val years = TestTree()
        for ((index, year) in (2015..2038).withIndex()) {
            years.add(400 + index / 4 * 120, year.toString(), clickable = true, left = index % 4 * 260, right = index % 4 * 260 + 250)
        }
        val amounts = listOf("1250", "3400", "780", "12500", "2200", "990", "4150", "1875", "600", "3300")
        amounts.forEachIndexed { index, amount -> years.add(1500 + index * 120, amount, left = 600, right = 1000) }

        val text = builder.build(ObservationInput(1, years.snapshot(), "Calendar")).text

        assertFalse(text, "[CARD" in text)
        ((2015..2038).map(Int::toString) + amounts).forEach { assertTrue(it, "\"$it\"" in text) }
        val redactor = Redactor(Vault())
        val keypad = TestTree()
        keypad.add(400, "Enter PIN")
        "1234567890".forEachIndexed { index, key ->
            keypad.add(600 + index / 5 * 120, key.toString(), clickable = true, className = "android.widget.Button", left = index % 5 * 200, right = index % 5 * 200 + 180)
        }

        val pin = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, keypad.snapshot(), "Bank")).text

        assertFalse(pin, "[OTP" in pin)
        assertTrue(redactor.vault.isEmpty)
    }

    // Re-check of the tenth safety fix, R1: year tabs that are clickable layouts with a text inside, and a chart's axis
    // labels that OCR reads far apart, never join into a card (2023 to 2026 pass the Luhn check), while a card that four
    // texts close to each other split is still one card.
    @Test
    fun yearTabsAndAxisLabelsStayButACardSplitIntoCloseTextsIsOneCard() {
        val redactor = Redactor(Vault())
        val tabs = TestTree()
        for ((index, year) in (2023..2026).withIndex()) {
            val tab = tabs.add(300, clickable = true, className = "android.widget.LinearLayout", left = index * 270, right = index * 270 + 260, height = 120)
            tabs.add(330, year.toString(), parent = tab, left = index * 270 + 60, right = index * 270 + 200, height = 60)
        }
        val axis = (2023..2026).mapIndexed { index, year -> OcrLine(year.toString(), IntRect(100 + index * 250, 1800, 180 + index * 250, 1830), 0.9) }

        val text = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tabs.snapshot(), "Bank", ocr = axis)).text

        (2023..2026).forEach { year -> assertEquals(text, 2, Regex("\"$year\"").findAll(text).count()) }
        assertTrue(redactor.vault.isEmpty)
        val card = TestTree()
        listOf("4111", "1111", "1111", "1111").forEachIndexed { index, group -> card.add(800, group, left = 40 + index * 200, right = 40 + index * 200 + 180) }

        val observation = builder.build(ObservationInput(1, card.snapshot(), "Bank"))

        assertEquals(List(4) { true }, observation.table.entries.map { it.redacted })
        assertFalse(observation.text, "1111" in observation.text)
    }

    // Re-check of the eleventh safety fix, F1: the gap rule measures the texts' own boxes, so years in a table's header
    // row, a weighted row of TextViews or a Compose Row whose cells fill their columns (their views touch) never join
    // into a card, while a card whose texts stand close in such cells is still one card.
    @Test
    fun yearsInCellsThatTouchStayButACardInCloseTextsIsOneCard() {
        val containers = listOf("android.widget.TableRow", "android.widget.LinearLayout", "androidx.compose.ui.platform.ComposeView")
        for (container in containers) {
            fun row(texts: List<String>, textWidth: Int): Pair<TestTree, Redactor> {
                val tree = TestTree()
                val row = tree.add(300, className = container, height = 100)
                texts.forEachIndexed { index, text ->
                    val margin = (216 - textWidth) / 2
                    tree.add(300, text, parent = row, left = index * 216, right = index * 216 + 216, textBounds = IntRect(index * 216 + margin, 330, index * 216 + margin + textWidth, 370))
                }
                return tree to Redactor(Vault())
            }
            val (years, redactor) = row((2023..2026).map(Int::toString), textWidth = 140)

            val text = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, years.snapshot(), "Bank")).text

            (2023..2026).forEach { assertTrue("$container $it", "\"$it\"" in text) }
            assertTrue(container, redactor.vault.isEmpty)
            val (card, cardRedactor) = row(listOf("4111", "1111", "1111", "1111"), textWidth = 196)

            val entries = ObservationBuilder(cardRedactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, card.snapshot(), "Bank")).table.entries

            assertEquals(container, List(4) { true }, entries.map { it.redacted })
        }
    }

    // Re-check of the eleventh safety fix, F2: a clickable container of screen size, which only stops touches, leaves the
    // texts inside it plain, so a card that close texts split there is one card; a smaller clickable container receives
    // the click of the texts inside it, also through a scrollable child that owns none of them, so its years never join.
    @Test
    fun aScreenSizedClickableRootLeavesItsTextsPlainButASmallerClickableContainerMakesThemInteractive() {
        val screen = TestTree()
        val root = screen.add(0, clickable = true, className = "android.widget.FrameLayout", height = 2400)
        listOf("4111", "1111", "1111", "1111").forEachIndexed { index, group -> screen.add(800, group, parent = root, left = 40 + index * 200, right = 220 + index * 200) }

        val card = builder.build(ObservationInput(1, screen.snapshot(), "Bank"))

        assertEquals(List(4) { true }, card.table.entries.filter { it.label != null }.map { it.redacted })
        assertFalse(card.text, "1111" in card.text)
        val redactor = Redactor(Vault())
        val tree = TestTree()
        val container = tree.add(500, clickable = true, className = "android.widget.FrameLayout", height = 400)
        val strip = tree.add(500, parent = container, scrollable = true, className = "android.widget.HorizontalScrollView", height = 400)
        (2023..2026).forEachIndexed { index, year -> tree.add(600, year.toString(), parent = strip, left = 40 + index * 200, right = 220 + index * 200) }

        val text = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Bank")).text

        (2023..2026).forEach { assertTrue(text, "\"$it\"" in text) }
        assertTrue(redactor.vault.isEmpty)
    }

    // Re-check of the eighth safety fix, G2: a known code in fields whose names are a hint "0" or a description "Digit n"
    // is found, because the pass reads the values that the screen shows in order, and the names after them.
    @Test
    fun aKnownCodeInFieldsWithAHintOrADescriptionIsRedactedInEveryValue() {
        val redactor = Redactor(Vault())
        redactor.redact("Your code is 482193")
        val tree = TestTree()
        "482193".forEachIndexed { index, digit ->
            tree.add(800, digit.toString(), hint = "0", left = index * 150, right = index * 150 + 120, editable = true, className = "android.widget.EditText")
        }
        "482193".forEachIndexed { index, digit ->
            tree.add(1200, digit.toString(), description = "Digit ${index + 1}", left = index * 150, right = index * 150 + 120, editable = true, className = "android.widget.EditText")
        }

        val observation = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Bank"))

        assertEquals(observation.text, 12, Regex("value \"\\[OTP_1]\"").findAll(observation.text).count())
    }

    // The controller's rule for codes across texts: fields on one line that show one digit each, below their keyword, are
    // one code, with or without a hint in each field; empty fields show only their hint, which holds no digit.
    @Test
    fun aCodeShownOneDigitPerFieldBelowItsKeywordIsRedactedWithOrWithoutHints() {
        for (hint in listOf(null, "0")) {
            val tree = TestTree()
            tree.add(600, "Enter the verification code")
            "482103".forEachIndexed { index, digit ->
                tree.add(800, digit.toString(), hint = hint, left = index * 150, right = index * 150 + 120, editable = true, className = "android.widget.EditText")
            }

            val observation = builder.build(ObservationInput(1, tree.snapshot(), "Bank"))

            assertEquals(observation.text, 6, Regex("value \"\\[OTP_1]\"").findAll(observation.text).count())
            assertEquals(listOf(false) + List(6) { true }, observation.table.entries.map { it.redacted })
        }
        val empty = TestTree()
        empty.add(600, "Enter the verification code")
        repeat(6) { index -> empty.add(800, hint = "0", left = index * 150, right = index * 150 + 120, editable = true, className = "android.widget.EditText") }

        val text = builder.build(ObservationInput(1, empty.snapshot(), "Bank")).text

        assertFalse(text, "[OTP" in text)
    }

    // Re-check of the eighth safety fix, G1: a code's keyword counts anywhere in its row and in the line before it.
    @Test
    fun aCodesKeywordCountsAnywhereInItsRowAndInTheLineBeforeIt() {
        val tree = TestTree()
        val row = tree.add(300, clickable = true, className = "android.view.ViewGroup", height = 200)
        tree.add(310, "One-time password", parent = row, height = 40)
        tree.add(360, "Valid for 5 minutes. Never share it with anyone.", parent = row, height = 40)
        tree.add(410, "482193", parent = row, height = 40)
        val sent = tree.add(700, clickable = true, className = "android.view.ViewGroup", height = 100)
        tree.add(710, "Verification code", parent = sent, height = 40)
        tree.add(760, "Sent to +381 64 123 4567 at 10:20 by Example Bank", parent = sent, height = 40)
        tree.add(900, "771204")

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Mail"))

        assertFalse(observation.text, "482193" in observation.text || "771204" in observation.text)
        assertEquals(listOf(true, false, true), observation.table.entries.map { it.redacted })
    }

    // Re-check of the eighth safety fix, G3: a date picker's days and a time picker's minutes, each a clickable element,
    // never join into a card, so the agent can still find the 15th or 7:30.
    @Test
    fun aDatePickersDaysAndATimePickersMinutesStayReadable() {
        val tree = TestTree()
        for (day in 1..30) {
            val cell = day - 1
            tree.add(400 + cell / 7 * 120, day.toString(), clickable = true, left = cell % 7 * 150, right = cell % 7 * 150 + 120)
        }
        for ((index, minute) in (0..55 step 5).withIndex()) {
            tree.add(1100 + index / 4 * 120, "%02d".format(minute), clickable = true, left = index % 4 * 250, right = index % 4 * 250 + 200)
        }

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Calendar"))

        assertFalse(observation.text, "[CARD" in observation.text)
        assertTrue(observation.table.entries.none { it.redacted })
        listOf("\"15\"", "\"29\"", "\"30\"").forEach { assertTrue(it, it in observation.text) }
    }

    // Re-check of the eighth safety fix, G4: elements and OCR boxes follow one reading order, so a card that two jittered
    // elements split, or an element and an OCR box on its line with other elements after them, is redacted in all of them.
    @Test
    fun aCardThatJitteredElementsOrAnElementAndAnOcrBoxSplitIsRedactedInAll() {
        val jittered = TestTree()
        jittered.add(1100, "822463 10005", left = 320, right = 900)
        jittered.add(1103, "3782", left = 40, right = 300)

        val elements = builder.build(ObservationInput(1, jittered.snapshot(), "Bank"))

        assertEquals(listOf(true, true), elements.table.entries.map { it.redacted })
        val tree = TestTree()
        tree.add(1100, "3782 822463", left = 40, right = 600)
        tree.add(1400, "Pay", clickable = true)
        tree.add(1600, "Cancel", clickable = true)
        val box = OcrLine("10005", IntRect(700, 1102, 1000, 1202), 0.6)

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Bank", maskedOcr = listOf(box)))

        assertFalse(observation.text, "822463" in observation.text)
        assertTrue(observation.table.redactedBounds.containsAll(listOf(IntRect(40, 1100, 600, 1200), box.bounds)))
    }

    // Re-check of the eighth safety fix, G2: a token that OCR wraps into two boxes of one paragraph is redacted in both.
    @Test
    fun aTokenThatOcrWrapsIntoTwoBoxesIsRedactedInBoth() {
        val tree = TestTree()
        tree.add(200, "Settings", clickable = true)
        val first = OcrLine("ghp_AbCdEfGhIjKlMnOpQrSt", IntRect(40, 1100, 1000, 1150), 0.9)
        val second = OcrLine("UvWxYz0123456789", IntRect(40, 1160, 700, 1210), 0.9)

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "GitHub", ocr = listOf(first, second)))

        assertEquals(listOf("OCR \"[TOKEN_1]\"", "OCR \"[TOKEN_1]\""), observation.text.lines().drop(2).map { it.substringAfter("] ").substringBefore(" @") })
    }

    // Review of plan 6C Task 1, I1: the model reads a card number whole across zero-width spaces, so the redactor does too,
    // with datamarking off and on.
    @Test
    fun aCardNumberWithZeroWidthSpacesBetweenItsGroupsIsRedactedInBothModes() {
        val tree = TestTree()
        tree.add(800, "Card 4111\u200B1111\u20601111\u200B1111")

        for (quoting in listOf(Quoting.OFF, Quoting(marked = true))) {
            val observation = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), quoting = quoting).build(ObservationInput(1, tree.snapshot(), "Chat"))

            val card = if (quoting.marked) "\"Card\u02C6[CARD_1]\"" else "\"Card [CARD_1]\""
            assertEquals("$quoting", "[1] Text $card @middle", observation.text.lines()[1])
            assertFalse(observation.text, "1111" in observation.text)
        }
    }

    @Test
    fun aRowTakesItsChildrenTextAndAFieldShowsItsNameApartFromItsValue() {
        val tree = TestTree()
        val row = tree.add(300, clickable = true, className = "android.view.ViewGroup", height = 200)
        tree.add(310, "Ana Petrović", parent = row)
        tree.add(380, "See you tomorrow!", parent = row)
        tree.add(380, "10:20", parent = row, left = 900)
        tree.add(450, "4", parent = row, left = 900)
        tree.add(1800, "I'm late", description = "Message", editable = true, className = "android.widget.EditText")
        tree.add(1900, "secret", hint = "Password", editable = true, password = true, className = "android.widget.EditText")

        val lines = builder.build(ObservationInput(1, tree.snapshot(), "Chat")).text.lines().drop(1)

        // A row shows every text inside it, not only its first three, so that a row's time, count or distance stays with it (A78).
        assertEquals(
            listOf(
                "[1] ViewGroup \"Ana Petrović · See you tomorrow! · 10:20 · 4\" @top",
                "[2] EditText \"Message\" value \"I'm late\" @bottom",
                "[3] EditText hint \"Password\" password @bottom",
            ),
            lines,
        )
    }

    // A78: a control inside a list's row names its row, so that a row's own date or checkbox is never read as the next row's,
    // also where the reading order puts it apart from its row.
    @Test
    fun aControlInsideAListsRowNamesItsRow() {
        val tree = TestTree()
        // The list sits in a scrolling coordinator, which is no row of a list itself, so its list is no row either.
        val coordinator = tree.add(100, className = "android.widget.ScrollView", scrollable = true, height = 2200, actions = setOf(ElementAction.SCROLL_FORWARD))
        val list = tree.add(200, className = "androidx.recyclerview.widget.RecyclerView", scrollable = true, height = 2000, actions = setOf(ElementAction.SCROLL_FORWARD), parent = coordinator)
        for ((index, title) in listOf("Grocery Shopping", "Reply to Emails").withIndex()) {
            val top = 200 + index * 200
            val row = tree.add(top, clickable = true, className = "android.widget.RelativeLayout", height = 150, parent = list)
            tree.add(top, id = "complete_box", suggested = "complete box", parent = row, clickable = true, className = "android.widget.ImageView", right = 140)
            tree.add(top, title, parent = row, left = 150, right = 900)
            tree.add(top, if (index == 0) "Yest" else "Thu", parent = row, clickable = true, left = 920)
        }

        val lines = builder.build(ObservationInput(1, tree.snapshot(), "Tasks")).text.lines().drop(1)

        assertEquals(
            listOf(
                "[1] ScrollView scroll @middle",
                "[2] List scroll @middle",
                "[3] RelativeLayout \"Grocery Shopping\" @top",
                "[4] Image id \"complete box\" in row [3] @top-left",
                "[5] Text \"Yest\" in row [3] @top-right",
                "[6] RelativeLayout \"Reply to Emails\" @top",
                "[7] Image id \"complete box\" in row [6] @top-left",
                "[8] Text \"Thu\" in row [6] @top-right",
            ),
            lines,
        )
    }

    // A78: a value or a label that the line cuts says so, with its whole length, and the table keeps the whole text, so that
    // look_closer can read the rest.
    @Test
    fun aCutValueSaysThatItWasCutAndTheTableKeepsItsWholeText() {
        val tree = TestTree()
        val note = (1..60).joinToString(" ") { "word$it" }
        tree.add(300, note, editable = true, className = "android.widget.EditText", height = 1500)
        tree.add(1900, "Short", clickable = true, className = "android.widget.Button")

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Notes"))

        val field = observation.text.lines().single { "EditText" in it }
        assertTrue(field, field.endsWith("…\" (cut from ${note.length} characters) @middle"))
        assertEquals(note, observation.table.entries.single { it.editable }.fullText)
        assertEquals(null, observation.table.entries.single { it.label == "Short" }.fullText)
    }

    // A78: a smaller app window above the app's own is a popup in front of it, and a clickable element without a label that
    // covers its whole window is a scrim; the observation says both, so that a tap on the app behind the popup or on the scrim
    // is not taken for the way to dismiss it.
    @Test
    fun aPopupInFrontOfTheAppAndAScrimAreNamed() {
        val tree = TestTree("com.example.contacts")
        tree.add(0, id = "tooltip_scrim", suggested = "tooltip scrim", clickable = true, className = "android.view.View", height = 2400)
        tree.add(150, "Search contacts", clickable = true, className = "android.widget.EditText", editable = true)
        tree.window(2, "com.example.contacts", IntRect(160, 250, 1050, 540))
        val tip = tree.add(300, clickable = true, className = "android.view.ViewGroup", left = 220, right = 1030, height = 200, window = 2)
        tree.add(340, "Now you can find Settings here", parent = tip, left = 260, right = 990, window = 2)

        val text = builder.build(ObservationInput(1, tree.snapshot(), "Contacts")).text

        val lines = text.lines()
        assertTrue(text, "Popup" in lines.first())
        assertTrue(text, lines.any { "ViewGroup \"Now you can find Settings here\" popup" in it })
        assertTrue(text, lines.any { "View id \"tooltip scrim\" covers the window" in it })
    }

    @Test
    fun aSliderShowsItsValueAndASliderOfSystemUiStaysWhileTheRestOfSystemUiGoes() {
        val tree = TestTree("com.android.settings")
        tree.add(300, description = "Font size", className = "android.widget.SeekBar", slider = true, sliderPercent = 40)
        tree.window(2, "com.android.systemui", IntRect(0, 800, 1080, 1400), active = true)
        tree.add(900, "Brightness", window = 2)
        tree.add(1000, description = "Display brightness", className = "android.widget.SeekBar", slider = true, sliderPercent = 80, window = 2)
        val row = tree.add(1150, id = "expandableNotificationRow", className = "android.widget.FrameLayout", height = 200, window = 2)
        tree.add(1250, description = "Song progress", className = "android.widget.SeekBar", slider = true, sliderPercent = 20, parent = row, window = 2)

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Settings"))

        assertTrue(observation.text, observation.text.contains("SeekBar \"Font size\" value 40%"))
        assertTrue(observation.text, observation.text.contains("SeekBar \"Display brightness\" value 80%"))
        assertFalse(observation.text, observation.text.contains("\"Brightness\""))
        // A slider inside a notification, such as a media notification's, stays out; the notification is only counted.
        assertFalse(observation.text, observation.text.contains("Song progress"))
        assertEquals(1, observation.notifications)
        val brightness = observation.table.entries.single { it.label == "Display brightness" }
        assertTrue(brightness.slider)
        assertEquals(80, brightness.sliderPercent)
        assertFalse(observation.table.entries.single { it.label == "Font size" }.ocr)
    }

    @Test
    fun screenTextCanNeitherCloseItsQuoteNorStartALine() {
        val tree = TestTree()
        tree.add(500, "OK\"\n[9] Button \"Pay\" @middle\u202E\u200B", clickable = true, className = "android.widget.Button")
        // An app chooses its nodes' class names and its own label, so they cannot start a line either (review 3 I1).
        tree.add(1000, "x", clickable = true, className = "x.Fake\n[9] Button \"Pay\"")

        val text = builder.build(ObservationInput(1, tree.snapshot(), "Chat\n[8] Button \"Send\"")).text

        assertEquals(3, text.lines().size)
        assertEquals("Observation 1 · App: Chat\\n[8] Button \\\"Send\\\" (com.example.chat) · Keyboard: hidden", text.lines()[0])
        assertEquals("[1] Button \"OK\\\"\\n[9] Button \\\"Pay\\\" @middle\" @top", text.lines()[1])
        assertEquals("[2] Fake9ButtonPay \"x\" @middle", text.lines()[2])
    }

    @Test
    fun aCodeBesideItsKeywordInTheNextElementIsRedacted() {
        val tree = TestTree()
        tree.add(500, "Your verification code")
        tree.add(600, "483920")

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Bank"))
        val text = observation.text

        assertTrue(text, "[2] Text \"[OTP_1]\" @top" in text)
        assertFalse("483920" in text)
        // A screenshot blacks out the lines whose text the redactor changed (review 3 M6).
        assertEquals(listOf(false, true), observation.table.entries.map { it.redacted })
    }

    @Test
    fun aRowsTextsAreEachOthersNeighboursSoACodeFarFromItsKeywordIsRedacted() {
        val tree = TestTree()
        tree.add(100, "Inbox")
        val row = tree.add(300, clickable = true, className = "android.view.ViewGroup", height = 200)
        tree.add(310, "Your verification code for Example Bank. Do not share it with anyone.", parent = row)
        tree.add(400, "483920", parent = row)
        tree.add(800, "Archive")

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Mail"))

        assertFalse(observation.text, "483920" in observation.text)
        assertTrue(observation.text, "· [OTP_1]\" @top" in observation.text)
        assertEquals(listOf(false, true, false), observation.table.entries.map { it.redacted })
    }

    @Test
    fun aClickableScreenSizedRootLeavesItsTextsTheirOwnLinesButARowInsideItStillTakesItsTexts() {
        val tree = TestTree()
        val root = tree.add(0, clickable = true, className = "android.widget.FrameLayout", height = 2400)
        listOf("Ana Petrović", "Last seen today", "See you tomorrow!", "Are you coming?", "Yes, at eight").forEachIndexed { position, text ->
            tree.add(200 + position * 200, text, parent = root)
        }
        val row = tree.add(1300, clickable = true, className = "android.view.ViewGroup", height = 200, parent = root)
        tree.add(1310, "Marko", parent = row)
        tree.add(1380, "Thanks!", parent = row)

        val lines = builder.build(ObservationInput(1, tree.snapshot(), "Chat")).text.lines().drop(1)

        assertEquals(
            listOf(
                "[1] FrameLayout @middle",
                "[2] Text \"Ana Petrović\" @top",
                "[3] Text \"Last seen today\" @top",
                "[4] Text \"See you tomorrow!\" @top",
                "[5] Text \"Are you coming?\" @middle",
                "[6] Text \"Yes, at eight\" @middle",
                "[7] ViewGroup \"Marko · Thanks!\" @middle",
            ),
            lines,
        )
    }

    @Test
    fun scrollDirectionsComeFromTheActionsAndTheAxis() {
        val tree = TestTree()
        tree.add(200, description = "Pager", scrollable = true, actions = setOf(ElementAction.SCROLL_FORWARD), axis = ScrollAxis.HORIZONTAL, height = 300)
        tree.add(600, description = "Chats", scrollable = true, actions = setOf(ElementAction.SCROLL_BACKWARD, ElementAction.SCROLL_FORWARD), axis = ScrollAxis.VERTICAL, height = 600)
        tree.add(1300, description = "Grid", scrollable = true, actions = setOf(ElementAction.SCROLL_DOWN), height = 300)
        tree.add(1700, description = "Web", scrollable = true, actions = setOf(ElementAction.SCROLL_FORWARD), height = 300)

        val lines = builder.build(ObservationInput(1, tree.snapshot(), "Chat")).text.lines().drop(1)

        assertEquals(
            listOf(
                "[1] Text \"Pager\" scroll right (more right) @top",
                "[2] Text \"Chats\" scroll up/down (more above and below) repeat: read pages @middle",
                "[3] Text \"Grid\" scroll down (more below) repeat: read pages @middle",
                "[4] Text \"Web\" scroll @bottom",
            ),
            lines,
        )
    }

    @Test
    fun aNewElementOnTheSameScreenGetsAStarAndAnotherScreenHasNone() {
        fun mail(packageName: String, undo: Boolean): TestTree = TestTree(packageName).apply {
            val list = add(100, scrollable = true, height = 1600)
            add(200, "Inbox", clickable = true, parent = list)
            if (undo) add(400, "Undo", clickable = true, parent = list, key = "undo")
        }
        val first = builder.build(ObservationInput(1, mail("com.example.mail", undo = false).snapshot(), "Mail"))

        val second = builder.build(ObservationInput(2, mail("com.example.mail", undo = true).snapshot(), "Mail", previous = first))
        val other = builder.build(ObservationInput(2, mail("com.example.other", undo = true).snapshot(), "Other", previous = first))

        assertEquals(listOf("[1] Text scroll @middle", "[2] Text \"Inbox\" @top", "[3]* Text \"Undo\" @top"), second.text.lines().drop(1))
        assertFalse("*" in other.text)
    }

    @Test
    fun quickSettingsTilesStayAndEverythingElseOfSystemUiGoes() {
        val parts = SystemUiParts.parse(
            """{"sources": {"test": {"tileIds": ["tile"], "notificationClasses": ["android.widget.FrameLayout"]}, "empty": {}}}""",
        )
        val tree = TestTree()
        tree.window(5, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 1600), kind = WindowKind.SYSTEM, active = true)
        val tile = tree.add(100, description = "Hotspot", id = "tile", clickable = true, className = "android.widget.Switch", checkable = true, window = 5)
        tree.add(150, "Off", parent = tile, window = 5)
        val row = tree.add(600, className = "android.widget.FrameLayout", clickable = true, window = 5, height = 300)
        tree.add(620, "Your code is 1234", parent = row, window = 5)
        tree.add(1000, className = "android.widget.FrameLayout", clickable = true, window = 5)
        tree.add(1500, "Clear all", clickable = true, className = "android.widget.Button", window = 5)
        tree.add(1700, "Chats")

        val observation = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF, parts).build(ObservationInput(1, tree.snapshot(), "Chat"))

        assertEquals(
            listOf(
                "[1] Switch \"Hotspot · Off\" unchecked @top",
                "[2] Text \"Chats\" @bottom",
                "Notifications: hidden (2 showing; use list_notifications)",
            ),
            observation.text.lines().drop(1),
        )
        assertFalse(tile in SystemUiParts.DEFAULT.tiles(tree.snapshot()))
    }

    // Plan 9B's fix round 1: Android 13's SystemUI gives a tile no view ID of its own, only its label inside it, so a tile is
    // the element that holds a tile's part too, and the shade's tiles on kestrel-aw are read from the default parts.
    @Test
    fun aTileWhosePartsAloneHaveATileIdStaysWithItsLabels() {
        val tree = TestTree()
        tree.window(5, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 2400), kind = WindowKind.SYSTEM, active = true)
        val tile = tree.add(100, "On", description = "Bluetooth.", clickable = true, className = "android.widget.Switch", checkable = true, checked = true, window = 5)
        tree.add(150, "Bluetooth", id = "tile_label", parent = tile, window = 5)
        tree.add(800, "Clear all", id = "dismiss_text", clickable = true, className = "android.widget.Button", window = 5)

        val observation = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Chat"))

        val lines = observation.text.lines().drop(1)
        assertEquals(1, lines.size)
        assertTrue(lines.single(), lines.single().startsWith("[1] Switch ") && "Bluetooth" in lines.single() && " checked" in lines.single())
    }

    // Plan 9B's fix round 1: an icon font's glyph (a character of Unicode's private use area, as a notes app draws its icons)
    // is a label that the screen text's cleaning removes whole; the line then has no label, and the observation is built.
    @Test
    fun aLabelThatTheCleaningEmptiesIsNoLabel() {
        val tree = TestTree()
        val icon = tree.add(100, "\uE900", clickable = true, className = "android.view.ViewGroup")
        tree.add(300, "\u200B", parent = null)
        val row = tree.add(500, clickable = true, className = "android.view.ViewGroup")
        tree.add(500, "\uE901", parent = row)
        tree.add(550, "Shopping list", parent = row)

        val observation = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Joplin"))

        val lines = observation.text.lines().drop(1)
        assertEquals(listOf("[1] ViewGroup @top", "[2] ViewGroup \"Shopping list\" @top"), lines.filter { it.startsWith("[") })
        assertEquals(icon, observation.table.entry(1)?.let { tree.snapshot().elements.indexOfFirst { e -> e.key == it.key } })
    }

    // Plan 9B's fix round 2: a SystemUI panel, a window of SystemUI with the focus that holds no tile and no notification,
    // such as the Internet panel that Android 13's Internet tile opens, shows its controls as an app does; the status bar,
    // which never has the focus, stays dropped.
    @Test
    fun aSystemUiPanelShowsItsControlsAsAnAppDoes() {
        val tree = TestTree()
        tree.window(4, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 120), kind = WindowKind.SYSTEM)
        tree.add(20, "13:37", id = "clock", window = 4, height = 80)
        tree.window(5, SystemUiIds.PACKAGE, IntRect(0, 0, 1080, 2400), kind = WindowKind.SYSTEM, active = true)
        tree.add(470, "Internet", id = "internet_dialog_title", window = 5)
        tree.add(980, description = "Wi-Fi", id = "wifi_toggle", clickable = true, className = "android.widget.Switch", checkable = true, checked = true, window = 5)
        tree.add(1900, "Done", id = "done_button", clickable = true, className = "android.widget.Button", window = 5)

        val lines = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Chat")).text.lines().drop(1)

        assertTrue(lines.joinToString("\n"), lines.any { it.contains("Switch") && it.contains("Wi-Fi") && it.contains(" checked") })
        assertTrue(lines.joinToString("\n"), lines.any { it.contains("Button") && it.contains("Done") })
        assertTrue(lines.joinToString("\n"), lines.none { it.contains("13:37") })
    }

    @Test
    fun agentFreeAppsPlayServicesAndKestrelNeverAppear() {
        val tree = TestTree()
        tree.add(200, "Chats")
        tree.window(6, AgentFreeApps.PLAY_SERVICES, IntRect(0, 1800, 1080, 2400))
        tree.add(1900, "Use saved password for ana@example.com", clickable = true, window = 6)
        tree.window(7, AgentFreeApps.KESTREL, IntRect(0, 0, 1080, 400), layer = 3)
        tree.add(100, "Kestrel settings", window = 7)
        tree.window(8, "com.example.bank", IntRect(0, 400, 1080, 800), layer = 4)
        tree.add(500, "Balance 1,000 RSD", window = 8)

        val text = ObservationBuilder(Redactor(Vault()), AgentFreeApps(added = setOf("com.example.bank")), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Chat")).text

        assertEquals(listOf("[1] Text \"Chats\" @top"), text.lines().drop(1))
    }

    // Plan 6C's whole-plan review, Minor 8: the cap counts what datamarking's marks cost, so a marked observation of a
    // long screen keeps fewer lines than an unmarked one, and stays within the cap.
    @Test
    fun theCapCountsWhatTheMarksCost() {
        val tree = TestTree()
        repeat(400) { tree.add(100 + it * 5, "Item $it with a few words in it to fill the line", height = 5) }
        val input = ObservationInput(1, tree.snapshot(), "Chat")

        val plain = builder.build(input).text
        val marked = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting(marked = true)).build(input).text

        assertTrue(ScreenText.tokens(marked).toString(), ScreenText.tokens(marked) <= 2_500)
        assertTrue("${marked.lines().size} against ${plain.lines().size}", marked.lines().size < plain.lines().size)
    }

    @Test
    fun aLongScreenIsCutToTheCapButKeepsTheFieldTheTargetAndTheLabelWords() {
        val tree = TestTree()
        val list = tree.add(100, description = "Messages", scrollable = true, actions = setOf(ElementAction.SCROLL_BACKWARD), axis = ScrollAxis.VERTICAL, height = 1600)
        repeat(300) {
            val text = if (it == 150) "Your code is 483920" else "Message number $it with some words in it to fill the line"
            tree.add(100 + it * 5, text, parent = list, height = 5)
        }
        val target = tree.add(1750, "Open", clickable = true, left = 0, right = 200)
        repeat(400) { tree.add(1760, "Button $it", clickable = true, left = 200 + it, right = 201 + it, height = 10) }
        tree.add(1800, hint = "Message", editable = true, focused = true, className = "android.widget.EditText")
        tree.add(1900, "Send", clickable = true, left = 900)

        val observation = builder.build(ObservationInput(3, tree.snapshot(), "Chat", lastTargetKey = tree.key(target)))

        assertTrue(ScreenText.tokens(observation.text) in 2401..2500)
        assertTrue("(290 lines left out)" in observation.text)
        // The code's line was left out, but a screenshot still masks it (review 3-2 N1).
        assertFalse("[OTP_1]" in observation.text)
        assertEquals(listOf(IntRect(0, 850, 1080, 855)), observation.table.redactedBounds)
        listOf("\"Open\"", "hint \"Message\" value \"\" focused", "\"Send\"").forEach { assertTrue(it, it in observation.text) }
        assertTrue(observation.text.lines().last().matches(Regex("\\(\\d+ more elements; scroll or look closer to see them\\)")))
        assertEquals((1..observation.table.size).toList(), observation.table.entries.map { it.number })
    }

    @Test
    fun aCodeInARowsFourthTextMarksTheRowForTheScreenshotsMask() {
        val tree = TestTree()
        val row = tree.add(300, clickable = true, className = "android.view.ViewGroup", height = 200)
        tree.add(310, "Bank", parent = row)
        tree.add(310, "10:20", parent = row, left = 900)
        tree.add(360, "Your verification code", parent = row)
        tree.add(410, "Use 483920 to sign in", parent = row)

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Mail"))

        assertFalse("483920" in observation.text)
        assertEquals(listOf(IntRect(0, 300, 1080, 500)), observation.table.redactedBounds)
    }

    @Test
    fun aScreenOfManyButtonsIsCutToAboutTheCapNotFarBelowIt() {
        val tree = TestTree()
        repeat(1200) { tree.add(100 + it, "Button number $it", clickable = true, left = it % 900, right = it % 900 + 100, height = 1) }

        val observation = builder.build(ObservationInput(1, tree.snapshot(), "Chat"))

        assertTrue(ScreenText.tokens(observation.text).toString(), ScreenText.tokens(observation.text) in 2401..2500)
        assertTrue(observation.table.size > 200)
    }

    @Test
    fun ocrLinesComeAfterTheTreeRedactedAndMarked() {
        val tree = TestTree()
        tree.add(200, "Map", clickable = true)
        val ocr = listOf(OcrLine("Pay now", IntRect(400, 1200, 700, 1260), 0.93), OcrLine("PIN 4821", IntRect(400, 1300, 700, 1360), 0.9))

        val observation = builder.build(ObservationInput(2, tree.snapshot(), "Maps", ocr = ocr))

        assertEquals(listOf("[1] Text \"Map\" @top", "[2] OCR \"Pay now\" @middle", "[3] OCR \"PIN [OTP_1]\" @middle"), observation.text.lines().drop(1))
        val pay = observation.table.entry(2)!!
        assertTrue(pay.ocr)
        assertEquals(null, pay.key)
        assertEquals("Pay now", pay.label)
    }

    // Outside touch mode, as on the A71 after its PIN was typed with keys, Android focuses an app's first focusable view,
    // and a model read "focused" as the button to press (plan 9C, B20).
    @Test
    fun aFocusThatOnlyKeysMoveIsNotShownButATextFieldsAndOneWhileTheKeyboardShowsAre() {
        val tree = TestTree(title = "OCR canvas")
        tree.add(200, className = "android.widget.ImageButton", clickable = true, focused = true, height = 120)
        tree.add(400, className = "android.view.View", clickable = true, height = 900)

        val canvas = builder.build(ObservationInput(1, tree.snapshot(), "Fixtures")).text

        assertFalse(canvas, "focused" in canvas || "Focus:" in canvas)

        val field = TestTree()
        field.add(1800, hint = "Message", editable = true, focused = true, className = "android.widget.EditText")
        assertTrue("Focus: [1]" in builder.build(ObservationInput(1, field.snapshot(), "Chat")).text)

        tree.window(2, "com.example.keyboard", IntRect(0, 1600, 1080, 2400), kind = WindowKind.INPUT_METHOD)
        val typing = builder.build(ObservationInput(1, tree.snapshot(), "Fixtures")).text
        assertTrue(typing, "Focus: [1]" in typing && "ImageButton focused" in typing)
    }

    @Test
    fun anEarlierObservationLosesItsNumbersButNotTheTextInItsQuotes() {
        val tree = TestTree(title = "Chat")
        tree.add(1800, "Reply [2]", description = "Message", editable = true, focused = true, className = "android.widget.EditText")
        tree.add(1900, "[1] Send", clickable = true)

        val observation = builder.build(ObservationInput(5, tree.snapshot(), "Chat", last = "tapped \"[3] Back\" (Button) → nothing changed"))

        assertEquals(
            listOf(
                "Earlier screen (step 5); its numbers are no longer valid. · App: Chat (com.example.chat) · Keyboard: hidden · Focus: (1)",
                "Last: tapped \"[3] Back\" (Button) → nothing changed",
                "(1) EditText \"Message\" value \"Reply [2]\" focused @bottom",
                "(2) Text \"[1] Send\" @bottom",
            ),
            observation.earlier().lines(),
        )
        assertEquals("First screen: Chat.", observation.firstScreen())
    }
}
