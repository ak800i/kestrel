package dev.kestrel.screen.act

import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which input belongs to a field, whose app starts it a moment after the field got the focus (design spec, section 9.7). */
class InputBinderTest {
    private suspend fun bind(stale: Long?, vararg looks: Pair<Long?, Boolean>): Long? {
        val left = ArrayDeque(looks.toList())
        return InputBinder(tries = looks.size).bind(stale) { left.removeFirst().let { (generation, focused) -> InputBinder.Look(generation, focused) } }
    }

    @Test
    fun anInputIsTheFieldsOnceTheFieldKeptTheFocusWithIt() = runTest {
        assertEquals(4L, bind(null, 4L to true, 4L to true))
        assertEquals("one look apart", 50L, currentTime)
        // Kestrel gave the field the focus, and its input came later than the focus.
        assertEquals(5L, bind(4L, 4L to true, 4L to true, null to true, 5L to true, 5L to true))
    }

    @Test
    fun anotherFieldsInputIsNeverTheFields() = runTest {
        assertEquals("the input from before the focus", null, bind(4L, 4L to true, 4L to true, 4L to true))
        assertEquals("the focus went to another field", null, bind(null, 4L to true, 5L to false, 5L to false))
        assertEquals("the focus was away in between", null, bind(null, 4L to true, 4L to false, 4L to true))
        assertEquals("the field's input came right after a look", 5L, bind(null, 4L to true, 5L to true, 5L to true))
        assertEquals("no input", null, bind(null, null to true, null to true))
    }
}
