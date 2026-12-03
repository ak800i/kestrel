package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryEffect
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.MemorySpot
import dev.kestrel.agent.guidance.MemoryTexts
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The memory's checked writes (spec 22.5.5; D44; plan 8E). */
class MemoryWriterTest {
    private val rows = MemoryRows()
    private var ids = 0
    private val store = CustomizationStore(CustomizationContext.Owner, rows, { 1_000L }, { "id${++ids}" })
    private val writer = MemoryWriter(store)

    private suspend fun ready(change: MemoryChange) = writer.check(change) as MemoryCheck.Ready

    private suspend fun text(path: String) = store.memory().first { it.path == path }.entries

    private suspend fun facts(vararg facts: StoredFact) =
        store.writing { it.commit(null, Layout.CONVERTED_FACTS, FactsFormat.write(facts.toList()), Origin.Conversion("facts"), Privacy.PRIVATE) }

    // Spec 22.5.5: an add makes Kestrel's own revision only after apply, into memory/owner.md, which a new file starts private.
    @Test
    fun anAddIsCheckedFirstAndWrittenOnlyByApply() = runTest {
        val check = ready(MemoryChange.Add("- mom → contact Mama"))

        assertEquals("memory/owner.md", check.path)
        assertEquals("mom → contact Mama", check.shown)
        assertTrue(store.memory().isEmpty())
        assertEquals(MemoryWrite.Done("memory/owner.md"), writer.apply(check, MemoryAuthor.KESTREL))
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Alias("mom", "contact Mama")), text("memory/owner.md"))
        val revision = store.itemDetail(store.view().items.single().id)!!.approved!!
        assertEquals(Origin.Kestrel, revision.origin)
        assertTrue(revision.private)
    }

    @Test
    fun anEntryThatIsNotOneReadableLineWithinItsLimitIsRefused() = runTest {
        assertEquals(MemoryCheck.Refused(MemoryRefusal.NOT_ONE_LINE), writer.check(MemoryChange.Add("a = b\nc = d")))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.EMPTY), writer.check(MemoryChange.Add("   ")))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.TOO_LONG), writer.check(MemoryChange.Add("x".repeat(EntryText.LIMIT + 1))))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.UNREADABLE), writer.check(MemoryChange.Add("k = \"open")))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.BAD_FILE), writer.check(MemoryChange.Add("a = b", file = "../owner")))
    }

    // Spec 22.5.5: no placeholder, and the redactor changes nothing in the entry or its decoded values.
    @Test
    fun aPlaceholderOrASecretInTheEntryOrItsDecodedValuesIsRefused() = runTest {
        assertEquals(MemoryCheck.Refused(MemoryRefusal.PLACEHOLDER), writer.check(MemoryChange.Add("code = [OTP_1]")))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.PLACEHOLDER), writer.check(MemoryChange.Add("code = \"\\u005BOTP_1]\"")))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.SECRET), writer.check(MemoryChange.Remember("card", "4111 1111 1111 1111")))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.SECRET), writer.check(MemoryChange.Add("card = \"\\u0034\\u0031\\u0031\\u0031 1111 1111 1111\"")))
        assertTrue(store.memory().isEmpty())
    }

    // The yes approves exactly what the question showed: a file that changed meanwhile is not written over.
    @Test
    fun aWriteIsRefusedWhenTheFileChangedSinceItsCheck() = runTest {
        val first = store.save(OwnEdit(null, "memory/owner.md", "- a = 1\n", null)) as ChangeResult.Done
        val check = ready(MemoryChange.Add("b = 2"))
        store.save(OwnEdit(first.item, "memory/owner.md", "- a = 3\n", first.revision))

        assertEquals(MemoryWrite.Changed, writer.apply(check, MemoryAuthor.KESTREL))
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("a", "3")), text("memory/owner.md"))
    }

    // Spec 22.3.5: change and remove find an entry by its line or its key, first in the store's order (the facts items first).
    @Test
    fun changeAndRemoveFindAnEntryByItsLineOrItsKeyInTheStoresOrder() = runTest {
        facts(StoredFact("gate code", "blue", FactWord.FACT, 5))
        store.save(OwnEdit(null, "memory/owner.md", "# Mine\n- Gate Code = red\n- I prefer Waze.\n", null))

        val change = ready(MemoryChange.Change("gate code", "gate code = green"))
        assertEquals(Layout.CONVERTED_FACTS, change.path)
        assertEquals("gate code = blue", (change.effect as MemoryEffect.Replace).previous)
        writer.apply(change, MemoryAuthor.KESTREL)
        writer.apply(ready(MemoryChange.Remove("- I prefer Waze.")), MemoryAuthor.KESTREL)

        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("gate code", "green")), text(Layout.CONVERTED_FACTS))
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("Gate Code", "red")), text("memory/owner.md"))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.NO_SUCH_ENTRY), writer.check(MemoryChange.Remove("nothing like it")))
        assertEquals(Layout.CONVERTED_FACTS, ready(MemoryChange.Remove("gate code")).path)
        assertEquals(MemoryCheck.Refused(MemoryRefusal.SAME), writer.check(MemoryChange.Change("Gate Code = red", "Gate Code = red")))
    }

    // Task 12's review M2: the Memory tab acts at an entry's spot, never by its text or key, so that deleting or editing
    // the note "Home" never touches the alias "home" before it; a spot of a revision that moved on is refused as CHANGED.
    @Test
    fun theMemoryTabsEditAndDeletionActAtTheirSpotOnly() = runTest {
        val saved = store.save(OwnEdit(null, "memory/owner.md", "# Mine\n- home → Main Street 1\n- Home\n- Office\n", null)) as ChangeResult.Done
        val home = MemorySpot("memory/owner.md", 2, saved.revision)

        val edited = ready(MemoryChange.Edited("Home is where the cat is", "memory/owner.md", home))
        assertEquals(home, (edited.effect as MemoryEffect.Replace).spot)
        val deleted = ready(MemoryChange.Deleted(home))
        assertEquals(MemoryEffect.Remove(home), deleted.effect)
        assertEquals("Home", deleted.shown)
        writer.apply(deleted, MemoryAuthor.OWNER)

        assertEquals(listOf(MemoryEntry.Alias("home", "Main Street 1"), MemoryEntry.Note("Office")), text("memory/owner.md"))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.CHANGED), writer.check(MemoryChange.Deleted(MemorySpot("memory/owner.md", 3, saved.revision))))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.CHANGED), writer.check(MemoryChange.Edited("Work", "memory/owner.md", MemorySpot("memory/owner.md", 3, saved.revision))))
    }

    // Kestrel's own "forget" (plan 8E): the owner's key finds its entry by the folded key, whatever its case and letters.
    @Test
    fun removeFindsAnEntryByItsFoldedKey() = runTest {
        store.save(OwnEdit(null, "memory/owner.md", "- Đorđe birthday = 4 May\n", null))

        val check = ready(MemoryChange.Remove("djordje BIRTHDAY"))

        assertEquals("memory/owner.md", check.path)
        assertEquals("Đorđe birthday = 4 May", check.shown)
        assertEquals(0, (check.effect as MemoryEffect.Remove).spot.index)
    }

    // Spec 22.5.6: a facts item keeps its structured form and stays private; an entry there stays an alias or a fact.
    @Test
    fun aFactsItemsEntryStaysAnAliasOrAFactAndPrivate() = runTest {
        facts(StoredFact("mom", "contact Mama", FactWord.ALIAS, 5), StoredFact("x", "y", FactWord.FACT, 6))

        assertEquals(MemoryCheck.Refused(MemoryRefusal.STRUCTURED), writer.check(MemoryChange.Change("mom", "just a note")))
        writer.apply(ready(MemoryChange.Remove("x")), MemoryAuthor.KESTREL)

        val read = FactsFormat.read(store.itemDetail(store.view().items.single().id)!!.approved!!.content) as FactsRead.Used
        assertEquals(listOf(StoredFact("mom", "contact Mama", FactWord.ALIAS, 5)), read.facts)
        assertTrue(store.itemDetail(store.view().items.single().id)!!.approved!!.private)
    }

    // Kestrel's own "remember": a key that the memory has gets its new value where it is, keeping its kind; else a new fact.
    @Test
    fun rememberChangesTheValueOfAKeyWhereItIsElseAddsAFact() = runTest {
        store.save(OwnEdit(null, "memory/owner.md", "- Mom → contact Mama\n", null))

        writer.apply(ready(MemoryChange.Remember("mom", "contact Mother")), MemoryAuthor.KESTREL)
        writer.apply(ready(MemoryChange.Remember("a \"key\"", "first\nsecond")), MemoryAuthor.KESTREL)

        assertEquals(
            listOf<MemoryEntry>(MemoryEntry.Alias("Mom", "contact Mother"), MemoryEntry.Fact("a \"key\"", "first\nsecond")),
            text("memory/owner.md"),
        )
    }

    // Spec 22.3.6: a memory file stays within 64 KB.
    @Test
    fun anAddThatWouldPassTheFilesLimitIsRefused() = runTest {
        // 65 lines of 1,002 bytes: 65,130 bytes, and one more entry passes 65,536.
        store.save(OwnEdit(null, "memory/owner.md", ("- " + "y".repeat(999) + "\n").repeat(65), null))

        assertEquals(MemoryCheck.Refused(MemoryRefusal.FILE_FULL), writer.check(MemoryChange.Add("z".repeat(999))))
    }

    // Review: an edited "remember" of a key that a facts item holds stays a change of that fact, which no second definition shadows.
    @Test
    fun anEditedRememberOfAnExistingFactReplacesThatFact() = runTest {
        facts(StoredFact("gate code", "blue", FactWord.FACT, 5))

        val first = ready(MemoryChange.Remember("gate code", "green"))
        val replaced = first.effect as MemoryEffect.Replace
        assertEquals("gate code = blue", replaced.previous)
        assertEquals("Change 'gate code = blue' to 'gate code = green'?", MemoryTexts.question(first))
        val edited = ready(first.edited("gate code = red")!!)
        assertEquals(replaced.spot, (edited.effect as MemoryEffect.Replace).spot)
        assertEquals(MemoryWrite.Done(Layout.CONVERTED_FACTS), writer.apply(edited, MemoryAuthor.KESTREL))

        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("gate code", "red")), text(Layout.CONVERTED_FACTS))
        assertEquals(listOf(Layout.CONVERTED_FACTS), store.memory().map { it.path })
        assertEquals(MemoryEntry.Fact("gate code", "red"), MemoryKeys.byKey(store.memory()).getValue("gate code"))
    }

    // Review: the written form is what the limit and the question measure: a value whose JSON string passes 1,000 characters
    // is refused, and an entry of 1,000 characters is asked about whole.
    @Test
    fun theWrittenFormIsWhatTheLimitAndTheQuestionMeasure() = runTest {
        val quotes = "\"".repeat(600)
        val full = "note " + "n".repeat(EntryText.LIMIT - 5)

        assertEquals(MemoryCheck.Refused(MemoryRefusal.TOO_LONG), writer.check(MemoryChange.Remember("k", quotes)))
        assertEquals(MemoryCheck.Refused(MemoryRefusal.TOO_LONG), writer.check(MemoryChange.Change("k", "k = x" + "\"".repeat(990))))
        val ready = ready(MemoryChange.Add(full))
        assertEquals("Remember this: '$full'?", MemoryTexts.question(ready))
    }

    // An edit acts on the entry that its question named only while that item is still what the question read.
    @Test
    fun anEditOfAnEntryThatChangedMeanwhileIsRefused() = runTest {
        val first = store.save(OwnEdit(null, "memory/owner.md", "- a = 1\n", null)) as ChangeResult.Done
        val question = ready(MemoryChange.Change("a", "a = 2"))
        store.save(OwnEdit(first.item, "memory/owner.md", "- a = 3\n", first.revision))

        assertEquals(MemoryCheck.Refused(MemoryRefusal.CHANGED), writer.check(question.edited("a = 4")!!))
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("a", "3")), text("memory/owner.md"))
    }

    // Spec 22.3.4: the owner's edit on the Memory tab is his own revision; a file that is not private stays so when it passes the gate.
    @Test
    fun theOwnersEditIsHisRevisionAndAPlainFileStaysPlainWhenItPassesTheGate() = runTest {
        val saved = store.save(OwnEdit(null, "memory/travel.md", "- home → Main Street 1\n", null)) as ChangeResult.Done

        assertEquals(MemoryWrite.Done("memory/travel.md"), writer.apply(ready(MemoryChange.Add("I prefer Waze.", file = "travel")), MemoryAuthor.OWNER))

        assertEquals(listOf(MemoryEntry.Alias("home", "Main Street 1"), MemoryEntry.Note("I prefer Waze.")), text("memory/travel.md"))
        val revision = store.itemDetail(store.view().items.single().id)!!.approved!!
        assertNotEquals(saved.revision, revision.id)
        assertEquals(Origin.OwnerEditor, revision.origin)
        assertFalse(revision.private)
    }
}
