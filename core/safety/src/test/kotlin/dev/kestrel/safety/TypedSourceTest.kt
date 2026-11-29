package dev.kestrel.safety

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a typed text's words came from (spec 12.3 and 16.5): the owner's words, what the task read, both, or neither. */
class TypedSourceTest {
    private val task = TaskSafety.start("show me my latest photo").copy(memoryValues = listOf("Maple Street 4"))

    private fun read(vararg texts: String) = ReadText().apply { texts.forEach(::add) }

    @Test
    fun eachWordIsTracedToTheOwnerToWhatTheTaskReadToBothOrToNeither() {
        val screen = read("Search your photos", "Recent")
        assertEquals(TypedSource.OWNER, TypedSource.of("latest photo", task, screen))
        // A memory value that the task used is the owner's too.
        assertEquals(TypedSource.OWNER, TypedSource.of("Maple street", task, screen))
        assertEquals(TypedSource.SCREEN, TypedSource.of("recent photos", task, screen))
        assertEquals(TypedSource.BOTH, TypedSource.of("latest photos", task, screen))
        assertEquals(TypedSource.NEITHER, TypedSource.of("newest photos", task, screen))
        assertEquals(TypedSource.NEITHER, TypedSource.of("!!", task, screen))
        assertEquals(TypedSource.CLEARED, TypedSource.of("  ", task, screen))
    }

    @Test
    fun aPlaceholderIsAValueThatTheTaskReadAndNeverTheOwners() {
        val owner = TaskSafety.start("type the code otp 1")
        assertEquals(TypedSource.SCREEN, TypedSource.of("[OTP_1]", owner))
        assertEquals(TypedSource.BOTH, TypedSource.of("code [OTP_1]", owner))
    }

    @Test
    fun onlyTheOwnersWordsAndAClearedFieldTypeTheRequest() {
        assertEquals(listOf(TypedSource.CLEARED, TypedSource.OWNER), TypedSource.entries.filter { it.typesRequest })
        assertTrue(TypedSource.of("my latest photo", task).typesRequest)
        assertFalse(TypedSource.of("my latest photos", task).typesRequest)
    }

    @Test
    fun aContactIsTracedByItsNamesWordsAndItsNumbersDigits() {
        val owner = TaskSafety.start("add Ana Petrovic with 064 123 4567")
        val card = read("Ana Petrovic", "Mobile +381 64 999 8888")
        assertEquals(TypedSource.OWNER, TypedSource.ofContact("Ana Petrovic", "064 123 4567", owner, card))
        // Every piece is on the card, so the card holds it all, although the name is his too.
        assertEquals(TypedSource.SCREEN, TypedSource.ofContact("Ana Petrovic", "+381 64 999 8888", owner, card))
        assertEquals(TypedSource.BOTH, TypedSource.ofContact("Ana Petrovic", "+381 64 999 8888", owner, read("Mobile +381 64 999 8888")))
        assertEquals(TypedSource.SCREEN, TypedSource.ofContact("Petrovic", "64 999 8888", TaskSafety.start("add her"), card))
        assertEquals(TypedSource.NEITHER, TypedSource.ofContact("Ana Petrovic", "011 555 0000", owner, card))
        assertEquals(TypedSource.NEITHER, TypedSource.ofContact("!!", "064 123 4567", owner, card))
    }

    // A search, URL or address field composes no message (ContextRules.notMessageField); any other field does.
    @Test
    fun aFieldIsASearchFieldByItsWordsAndElseAMessageField() {
        fun field(hint: String? = null, viewId: String? = null) =
            ScreenElement("k", 1, hint = hint, label = hint, viewId = viewId, bounds = IntRect(0, 0, 100, 50), editable = true)

        assertEquals(FieldKind.SEARCH, FieldKind.of(field(hint = "Search your photos")))
        assertEquals(FieldKind.SEARCH, FieldKind.of(field(viewId = "org.mozilla.firefox:id/url_bar_title")))
        assertEquals(FieldKind.MESSAGE, FieldKind.of(field(hint = "Message")))
        assertEquals(FieldKind.MESSAGE, FieldKind.of(field()))
    }

    @Test
    fun readTextPrintsOnlyCounts() {
        assertEquals("ReadText(words=4, numbers=1)", read("Mobile +381 64", "Ana").toString())
    }
}
