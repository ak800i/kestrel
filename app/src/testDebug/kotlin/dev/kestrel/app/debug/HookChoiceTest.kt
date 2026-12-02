package dev.kestrel.app.debug

import dev.kestrel.app.debug.TestHooks.HookError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HookChoiceTest {
    @Test
    fun aValueTakesItsWordsThingAndAnyOtherValueIsAnErrorThatListsEveryWordInOrder() {
        val choice = HookChoice("do", linkedMapOf("new" to 1, "expire" to 2, "limits-check" to 3))

        assertEquals(2, choice.of("expire"))
        assertEquals("add --es do with one of new, expire or limits-check", choice.missing)
        for (value in listOf("other", null, "Expire")) {
            assertEquals(choice.missing, assertThrows(HookError::class.java) { choice.of(value) }.message)
        }
        assertEquals("add --es on with one of yes", HookChoice("on", mapOf("yes" to true)).missing)
    }
}
