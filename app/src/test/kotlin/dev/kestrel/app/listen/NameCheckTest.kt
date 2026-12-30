package dev.kestrel.app.listen

import dev.kestrel.voice.OwnNames
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What Kestrel refuses as its own name, with the word list that the app contains (design spec, section 8.3). */
class NameCheckTest {
    private val words = File("src/main/assets/english-words.txt").readLines().toSet()
    private var contacts: List<String>? = null
    private val places = File("src/main/assets/place-names.txt").readLines().toSet()
    private val check = NameCheck({ words }, { places }, { contacts }, spells = { 'q' !in it })

    private fun assertRefused(refusal: NameRefusal?, vararg names: String) = runTest {
        for (name in names) assertEquals(name, refusal, check.refusal(name))
    }

    @Test
    fun everySuggestedNamePassesTheCheckItself() = assertRefused(null, *OwnNames.SUGGESTED.toTypedArray())

    @Test
    fun aMadeUpNameIsTakenInAnyLetterCaseAndWithSerbianLetters() = assertRefused(null, "Tovari", " tovari ", "Zeleniš", "Žirafko")

    @Test
    fun aNameIsOneWordOfLetters() = assertRefused(NameRefusal.NOT_ONE_WORD, "", "  ", "Big Tovari", "R2D2", "Tovari2", "...", "宮本")

    @Test
    fun aNameHasEnoughSoundsAndNotTooMany() {
        assertRefused(NameRefusal.TOO_SHORT, "Eva", "Rex", "Zoki", "Sprint", "Krunch")
        assertRefused(NameRefusal.TOO_LONG, "Tovaritovarita")
    }

    @Test
    fun kestrelItselfNeedsNoSecondName() = assertRefused(NameRefusal.KESTREL, "Kestrel", "Kestral", "Castrol")

    // An instant command must never read as the name, nor the name as a command.
    @Test
    fun aCommandAndWhatIsCloseToOneAreRefused() =
        assertRefused(NameRefusal.COMMAND, "Stop", "scroll", "Skroll", "cancel", "Kansel", "answer", "Decline", "Speaker", "Stopa", "Remembar", "Screenshot")

    @Test
    fun anOrdinaryWordIsRefused() = assertRefused(NameRefusal.ORDINARY_WORD, "banana", "Domino", "computer", "window", "Monday")

    @Test
    fun aNameOfHisContactsIsRefusedWhileKestrelMayReadThem() {
        assertRefused(null, "Tovari")
        contacts = listOf("Ana Petrović", "Tóvari Junior")
        assertRefused(NameRefusal.CONTACT, "Tovari", "Petrovic")
        assertRefused(null, "Montana")
    }

    // One piece that the keyword model does not know would end the process.
    @Test
    fun aNameThatTheModelCannotSpellIsRefused() = assertRefused(NameRefusal.NOT_SPELLABLE, "Taqari")

    @Test
    fun aNameThatIsAlsoAPlaceIsTakenAndSaid() = runTest {
        for (name in listOf("Montana", "Verona", "Kikinda", "Čačak")) assertTrue(name, check.isPlace(name))
        for (name in listOf("Mikado", "Columbo", "Tovari")) assertFalse(name, check.isPlace(name))
        assertNull(check.refusal("Verona"))
    }

    @Test
    fun theListsHoldWordsAsNamesAreCompared() {
        assertTrue(words.size > 30_000 && places.size > 20_000)
        assertTrue((words + places).all { word -> word.all { it in 'a'..'z' } })
        assertEquals(emptySet<String>(), words intersect places)
    }
}
