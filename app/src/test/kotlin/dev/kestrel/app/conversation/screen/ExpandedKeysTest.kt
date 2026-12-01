package dev.kestrel.app.conversation.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expanded rows and blocks, which the screen saves (spec 22.2.4; plan 8B). */
class ExpandedKeysTest {
    @Test
    fun aKeyIsExpandedAndCollapsedByItsToggle() {
        val open = ExpandedKeys().toggled("412/0")

        assertTrue("412/0" in open)
        assertFalse("412/0" in open.toggled("412/0"))
    }

    // Spec 22.2.4: at most 200 keys are kept, the oldest expanded dropped first.
    @Test
    fun atMost200KeysAreKeptAndTheOldestGoesFirst() {
        val keys = (1..201).fold(ExpandedKeys()) { keys, n -> keys.toggled("$n/0") }

        assertEquals(ExpandedKeys.MAX, keys.keys.size)
        assertFalse("1/0" in keys)
        assertTrue("2/0" in keys && "201/0" in keys)
    }
}
