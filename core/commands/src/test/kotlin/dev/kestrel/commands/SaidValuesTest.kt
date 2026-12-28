package dev.kestrel.commands

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime

class SaidValuesTest {
    private fun times(text: String) = SaidValues(text).times.map { it.value.toString() }.toSet()

    @Test
    fun aTimeIsReadHoweverItIsSaid() {
        val said = mapOf(
            "set an alarm for 7" to setOf("07:00"), "wake me at seven o'clock" to setOf("07:00"), "alarm at 7:30" to setOf("07:30"), "alarm at 7.30" to setOf("07:30"),
            "half past seven" to setOf("07:30"), "seven thirty" to setOf("07:30"), "a quarter to eight" to setOf("07:45"), "quarter past 7 in the evening" to setOf("19:15"),
            "ten to eight" to setOf("07:50"), "20 minutes past six" to setOf("06:20"), "seven oh five" to setOf("07:05"), "7pm" to setOf("19:00"), "7 p.m." to setOf("19:00"),
            "19:30" to setOf("19:30"), "at 1930" to setOf("19:30"), "at 0730" to setOf("07:30"), "12 am" to setOf("00:00"), "at noon" to setOf("12:00"), "midnight tonight" to setOf("00:00"),
            "budilnik u 7 ujutru" to setOf("07:00"), "budilnik u 8 uvece" to setOf("20:00"),
            "at 6 in the morning and at 22:00" to setOf("06:00", "22:00"),
        )
        for ((text, times) in said) assertEquals(text, times, times(text))
    }

    @Test
    fun noTimeIsReadFromOtherNumbers() {
        for (text in listOf("a 5 minute timer", "brightness to 20 percent", "the 3rd of May", "my first meeting tomorrow", "in 2 hours")) {
            assertEquals(text, emptySet<String>(), times(text))
        }
    }

    @Test
    fun aDurationIsReadHoweverItIsSaid() {
        val said = mapOf(
            "a 5 minute timer" to setOf(300), "90 seconds" to setOf(90), "for an hour" to setOf(3_600), "half an hour" to setOf(1_800), "a minute and a half" to setOf(90),
            "two and a half minutes" to setOf(150), "1 hour and 30 minutes" to setOf(5_400), "a quarter of an hour" to setOf(900), "twenty five minutes" to setOf(1_500),
            "tajmer na 5 minuta" to setOf(300), "3 minutes, then 5 minutes" to setOf(180, 300), "at 7" to emptySet(),
        )
        for ((text, seconds) in said) assertEquals(text, seconds, SaidValues(text).durations.map { it.value }.toSet())
    }

    @Test
    fun aNumberIsReadFromItsLongestWords() {
        assertEquals(setOf(42, 7), SaidValues("forty two and 7").numbers.map { it.value }.toSet())
    }

    @Test
    fun aValueComesWithTheWordsThatSayIt() {
        fun words(said: SaidValues, of: Set<Int>) = said.words.filterIndexed { index, _ -> index in of }.joinToString(" ")
        val alarm = SaidValues("wake me at half past 7 in the evening after 8")
        assertEquals(listOf("half past 7 evening", "evening 8"), alarm.times.map { words(alarm, it.words) })
        val timer = SaidValues("start a 5 minute timer")
        assertEquals("5 minute", words(timer, timer.durations.single().words))
    }
}
