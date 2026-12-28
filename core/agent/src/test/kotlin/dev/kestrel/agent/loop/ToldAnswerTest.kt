package dev.kestrel.agent.loop

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the owner hears of a `finish` with an exact answer (spec 11.4). */
class ToldAnswerTest {
    private fun told(summary: String, answer: String, vararg said: String) = ToldAnswer.of(summary, answer, said.toList())

    @Test
    fun anAnswerThatTheOwnerDidNotHearComesAfterTheSummary() {
        assertEquals("I found the year on the page. The answer is 1940.", told("I found the year on the page.", "1940"))
        assertEquals("I found the year. The answer is 1940.", told("I found the year", "1940."))
        assertEquals("I read your list. The answer is Milk, Eggs.", told("I read your list.", "Milk\nEggs"))
        assertEquals("I checked the switch. The answer is on.", told("I checked the switch.", "on"))
        for ((summary, answer) in listOf(
            "It collapsed in 1950." to "1940", "You have three eggs." to "3 eggs and milk", "I looked at half past seven." to "7", "The alarm is at 7:30." to "8:30",
            "Your alarm rings at half past seven." to "19:30", "I looked nineteen forty up." to "40", "It takes 90 seconds." to "90 minutes", "It's 1.5 km away." to "15 km",
            "It's on Monday." to "Tue", "It is 7:30 pm." to "7:30 am",
        )) {
            assertEquals("$summary The answer is $answer.", told(summary, answer))
        }
    }

    @Test
    fun anAnswerThatTheSummaryGivesInAnyFormIsNotSaidTwice() {
        for ((summary, answer) in listOf(
            "Your alarm rings at half past seven." to "7:30", "It starts at 7:30 pm." to "19:30", "It starts at seven in the evening." to "7 PM", "It opens at 9 pm." to "9:00",
            "It is 1207 meters long." to "1,207", "It is 1,207 meters long." to "1207 meters", "It has one thousand two hundred and seven steps." to "1207",
            "The bridge collapsed in nineteen forty." to "1940", "It collapsed on November 7, 1940." to "1940", "It takes an hour and a half." to "90 minutes",
            "You have three eggs." to "3", "The battery is at 87%." to "87 percent", "The meeting is on Monday, December 28th." to "2026-12-28", "It's on Monday, December 28." to "Mon, Dec 28",
            "Steve Martin said it." to "Steve Martin", "You need eggs, and then milk." to "Milk\nEggs", "Yes, it is open." to "yes", "The answer is in Đorđe's note." to "Djordje's note",
        )) {
            assertEquals(summary, told(summary, answer))
        }
    }

    @Test
    fun whatKestrelAlreadySaidInTheTaskIsNotSaidAgain() {
        assertEquals("I read you the recipe.", told("I read you the recipe.", "Mix flour and water.", "Mix flour and water.", "Then wait."))
        assertEquals("I read you the recipe. The answer is Mix flour and salt.", told("I read you the recipe.", "Mix flour and salt.", "Mix flour and water."))
    }
}
