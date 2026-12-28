package dev.kestrel.commands.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {
    @Test
    fun spokenNumbersBecomeDigitsWithPlusStarAndHash() {
        assertEquals("0641234567", PhoneNumbers.digits("064 123 4567"))
        assertEquals("0641234567", PhoneNumbers.digits("064-123-4567."))
        assertEquals("0641234567", PhoneNumbers.digits("zero six four one two three four five six seven"))
        assertEquals("+381641234567", PhoneNumbers.digits("plus 381 64 123 45 67"))
        assertEquals("+381641234567", PhoneNumbers.digits("+381 (64) 123-4567"))
        assertEquals("*123#", PhoneNumbers.digits("star one two three hash"))
        assertEquals("#31#", PhoneNumbers.digits("pound 3 1 pound"))
        assertEquals("112", PhoneNumbers.digits("One one two."))
    }

    @Test
    fun anythingElseIsNoNumber() {
        assertNull(PhoneNumbers.digits("Ana"))
        assertNull(PhoneNumbers.digits("064 Ana"))
        assertNull(PhoneNumbers.digits("plus"))
        assertNull(PhoneNumbers.digits("064 plus 1"))
        assertNull(PhoneNumbers.digits(""))
        // A digit of another script is refused, never skipped, so that no other number comes out of it.
        assertNull(PhoneNumbers.digits("064 \u0661\u0662\u0663 4567"))
        assertNull(PhoneNumbers.digits("\u0661\u0661\u0662"))
    }

    @Test
    fun theScreensNumbersAreFoundAndDatesAreNot() {
        val text = "Office: +381 11 234 5678, mobile 064/123-45-67? No: 064 123 4567. Meeting on 17.11.2026 or 2026-11-17, room 12."
        val found = PhoneNumbers.find(text).map { text.substring(it) }

        assertEquals(listOf("+381 11 234 5678", "064/123-45-67", "064 123 4567"), found)
        assertEquals(listOf("(011) 234-5678"), PhoneNumbers.find("Call (011) 234-5678 today").map { "Call (011) 234-5678 today".substring(it) })
        for (date in listOf("17/11/26 at 10.30, code 12345", "Sent 17.11.2026 10:30", "17. 11. 2026.", "2026-11-17 10:30")) {
            assertTrue(date, PhoneNumbers.find(date).isEmpty())
        }
    }

    @Test
    fun aShortGroupAfterAWordIsNoPartOfTheNumberAndAmountsAndCoordinatesAreNoNumbers() {
        fun found(text: String) = PhoneNumbers.find(text).map { text.substring(it) }

        assertEquals(listOf("064 123 4567"), found("Room 12 064 123 4567"))
        assertEquals(listOf("064 123 4567"), found("Floor 3 064 123 4567"))
        // A group that starts with "0" begins the number, as in French and Dutch numbers.
        assertEquals(listOf("06 12 34 56 78"), found("Tél 06 12 34 56 78"))
        assertEquals(listOf("06 12345678"), found("Mobiel 06 12345678"))
        for (text in listOf("Total 1.250.000,00 RSD", "Total 250000,00 RSD", "Paid 1,250,000 today", "At 44.812345, 20.461234")) {
            assertEquals(text, emptyList<String>(), found(text))
        }
        // Phone numbers with dots still count.
        assertEquals(listOf("064.123.4567", "011.234.5678"), found("Call 064.123.4567 or 011.234.5678"))
    }

    @Test
    fun kestrelPressesCallOnlyForLongNumbersWithoutStarOrHash() {
        assertTrue(PhoneNumbers.mayAutoDial("0641234567"))
        assertTrue(PhoneNumbers.mayAutoDial("+381641234567"))
        assertFalse(PhoneNumbers.mayAutoDial("112"))
        assertFalse(PhoneNumbers.mayAutoDial("1234"))
        assertFalse(PhoneNumbers.mayAutoDial("*#06#"))
        assertFalse(PhoneNumbers.mayAutoDial("*1230641234567"))
    }

    @Test
    fun storedNumbersKeepTheirPausesWaitsAndExtensionsForThePhoneApp() {
        assertEquals("0641234567,123", PhoneNumbers.dialable("064 123 4567,123"))
        assertEquals("+381641234567;99", PhoneNumbers.dialable("+381 (64) 123-4567;99"))
        assertEquals("0641234567,12", PhoneNumbers.dialable("064 123 4567 ext. 12"))
        assertEquals("0641234567,12", PhoneNumbers.dialable("064 123 4567 x12"))
        assertEquals("0641234567;12", PhoneNumbers.dialable("0641234567w12"))
        assertEquals("0112345678", PhoneNumbers.dialable("011/234-5678"))
        assertNull(PhoneNumbers.dialable("1-800-FLOWERS"))
        assertTrue(PhoneNumbers.mayAutoDial("0641234567,123"))
        assertFalse(PhoneNumbers.mayAutoDial("112,5"))
        assertFalse(PhoneNumbers.mayAutoDial("1-800-FLOWERS"))
    }

    // The emergency number investigation: a number is read as Android's call path reads it, in ASCII digits only, so the
    // JVM's ASCII `\d` and Android's Unicode `\d` cannot give two readings.
    @Test
    fun aNumberIsReadAsAndroidsCallPathReadsItInAsciiDigits() {
        val shown = listOf(
            "\u202A112\u202C", "\u2066112\u2069", "112\u200E", "1\u200B12", "\uFEFF112", "1\u00AD12", "1\u02C612",
            "1\u20111\u20122", "11\u20132", "11\u22122", "11\u202F2", "11\u20092", "11\u20072", "11\u20022", "11\u30002",
            "11\u28002", "\u0661\u0661\u0662", "\u06F1\u06F1\u06F2", "\uFF11\uFF11\uFF12", "\u0967\u0967\u0968",
            "\uD835\uDFCF\uD835\uDFCF\uD835\uDFD0",
        )
        for (text in shown) assertEquals(text, "112", PhoneNumbers.dialable(text))
        assertEquals("+381641234567", PhoneNumbers.dialable("\uFF0B381 64 123 4567"))
        assertEquals("*#06#", PhoneNumbers.dialable("\uFF0A\uFF0306\uFF03"))
        assertEquals("0641234567,12", PhoneNumbers.dialable("\u0660\u0666\u0664 123 4567 \uFF58\u0661\u0662"))
        for (text in listOf("08:15", "17 Nov", "Ana 112", "11a2", "1\u00B2", "+1+2")) assertNull(text, PhoneNumbers.dialable(text))
        assertTrue(PhoneNumbers.dialable("\u0661\u0660\u0661\u0661\u0661\u0662\u0663")!!.all { it in '0'..'9' })
    }

    // Re-check of the second safety fix, M1: a default-ignorable mark renders as nothing, so Telecom dials 112.
    @Test
    fun aDefaultIgnorableMarkBetweenTheDigitsIsNoCharacterOfTheNumber() {
        for (text in listOf("11\u034F2", "112\uFE0F", "1\uFE001\u180B2", "11\uDB40\uDD002")) assertEquals(text, "112", PhoneNumbers.dialable(text))
    }

    // Re-checks of the third and fourth safety fixes, M2 and M1: a mark after a digit, a sign or a separator belongs to
    // it, as the plain form and the fold read it and as Telecom dials it; a mark at the start or after a letter makes no
    // number.
    @Test
    fun aKeycapOrAnUnderlineOnADigitIsTheDigit() {
        for (text in listOf("1\u20E31\u20E32\u20E3", "1\uFE0F\u20E31\uFE0F\u20E32\uFE0F\u20E3", "1\u03321\u03322\u0332", "1\u0332\u0301 12", "11 \u03322", "1-\u20E312")) {
            assertEquals(text, "112", PhoneNumbers.dialable(text))
        }
        assertEquals("*#06#", PhoneNumbers.dialable("*\u20E3#\u20E306#"))
        for (text in listOf("\u20E3112", "x\u0332112", "112,\u0332")) assertNull(text, PhoneNumbers.dialable(text))
    }

    // 1.4.0: what leaves the phone counts every long number, also those that "Copy this phone number" leaves out.
    @Test
    fun everyLongNumberCountsButForCompleteValidDatesAndTimes() {
        assertEquals(listOf("+381601234567", "0112345678"), PhoneNumbers.numbers("+381 (0)60 123-45-67 or 011/234 5678"))
        assertEquals(listOf("1250000", "44812345"), PhoneNumbers.numbers("1.250.000 at 44.812345"))
        assertEquals(listOf("06028122026"), PhoneNumbers.numbers("060 28 12 2026"))
        assertEquals(listOf("30022026"), PhoneNumbers.numbers("30.02.2026"))
        assertEquals(emptyList<String>(), PhoneNumbers.numbers("29.02.2028, 2026-12-28 10:30, May 3, 2026 and room 12345"))
    }

    @Test
    fun aNumberIsTheSameWithAndWithoutItsCountryPrefixAndNeverByAPart() {
        for ((a, b) in listOf("+381601234567" to "0601234567", "00381601234567" to "+381601234567", "+12025550143" to "2025550143", "381601234567" to "+381601234567")) {
            assertTrue("$a $b", PhoneNumbers.sameWhole(a, b) && PhoneNumbers.sameWhole(b, a))
        }
        for ((a, b) in listOf("0601234567" to "1234567", "+381601234567" to "1234567", "0601234567" to "0601234568", "+381601234567" to "+382601234567")) {
            assertFalse("$a $b", PhoneNumbers.sameWhole(a, b) || PhoneNumbers.sameWhole(b, a))
        }
    }
}
