package dev.kestrel.customization.skills

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.PinnedRoutine
import dev.kestrel.agent.guidance.SkillLink
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.PublishResult
import dev.kestrel.customization.store.Replays
import dev.kestrel.customization.store.RoutineOff
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The store's skills and routines (main spec 22.5.2, 22.6.2, 22.6.4 and 22.3.8; section 11.9; plan 8F, Task 2). */
class SkillOperationsTest {
    private var now = 1_000L
    private var clockReads = 0
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { clockReads++.let { now } }, { "id${++ids}" })

    private suspend fun save(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private suspend fun change(done: ChangeResult.Done, path: String, text: String) = store.save(OwnEdit(done.item, path, text, done.revision)) as ChangeResult.Done

    private fun skill(name: String, body: String, fields: String = "") = "---\nname: $name\ndescription: The $name skill.\n$fields---\n$body"

    private suspend fun guidance() = StoreGuidance(store, store.pin(), LearningScope.OFF)

    // The skill folder [name]'s members as the Skills tab shows them (SkillFolder.members), which a deletion checks.
    private suspend fun members(name: String) = store.skills.folders().single { it.name == name }.members

    // Spec 22.5.2 and 22.6.2: a command reads its pin's skills, each with its decoded fields and its body; a skill approved
    // after the pin is absent, a SKILL.md approved again reads as pinned, and a SKILL.md that is not used is absent.
    @Test
    fun theGuidanceGivesThePinsUsableSkillsWithTheirFieldsAndBodies() = runTest {
        val fields = "metadata:\n  version: \"1.2\"\ndisable-model-invocation: true\n"
        val alpha = save("skills/alpha/SKILL.md", "---\nname: alpha\ndescription: \"Sends photos \\u00e9.\"\n$fields---\nStep one.\n")
        val hidden = save("skills/hidden/SKILL.md", skill("hidden", "Quiet.\n", "user-invocable: false\n"))
        save("skills/broken/SKILL.md", skill("other-name", "Never read.\n"))
        val guidance = guidance()
        change(alpha, "skills/alpha/SKILL.md", "---\nname: alpha\ndescription: Changed.\n---\nStep two.\n")
        save("skills/late/SKILL.md", skill("late", "After the pin.\n"))

        val skills = guidance.skills()

        assertEquals(listOf("skills/alpha/SKILL.md", "skills/hidden/SKILL.md"), skills.map { it.path })
        val first = skills.first()
        assertEquals(listOf("alpha", alpha.revision, "Sends photos é.", "1.2", "Step one.\n"), listOf(first.name, first.revision, first.description, first.version, first.body))
        assertEquals(false to true, first.modelInvocable to first.userInvocable)
        assertEquals(listOf(hidden.revision, null, true, false), skills[1].let { listOf(it.revision, it.version, it.modelInvocable, it.userInvocable) })
        assertEquals(listOf("alpha" to "Changed.", "late" to "The late skill."), store.skills.startable().map { it.name to it.description })
    }

    // Spec 22.6.2 (plan 8F): a skill's links are the pin's loadable files of its folder, in link order; a linked image, a
    // missing file and a file approved after the pin are left out.
    @Test
    fun aSkillsLinksAreThePinsLoadableFilesOfItsFolderInLinkOrder() = runTest {
        val body = "Read [the steps](references/steps.md), [a photo](images/a.png), [gone](references/gone.md), " +
            "[later](references/later.md) and [notes](./notes.txt).\n"
        save("skills/photos/SKILL.md", skill("photos", body))
        val steps = save("skills/photos/references/steps.md", "Steps.\n")
        save("skills/photos/images/a.png", "PNG")
        val notes = save("skills/photos/notes.txt", "Notes.\n")
        val guidance = guidance()
        save("skills/photos/references/later.md", "Later.\n")

        val links = guidance.skills().single().links

        assertEquals(listOf("references/steps.md", "notes.txt"), links.map { it.file })
        assertEquals(listOf("skills/photos/references/steps.md", "skills/photos/notes.txt"), links.map { it.path })
        assertEquals(listOf(steps.revision, notes.revision), links.map { it.revision })
    }

    // Spec 22.6.2 and 22.5.2: a skill's file reads as the pin holds it; bytes that are no text, and a revision that the pin
    // does not hold, read as none.
    @Test
    fun aSkillsFileGivesThePinnedRevisionsText() = runTest {
        save("skills/photos/SKILL.md", skill("photos", "Read [the steps](references/steps.md).\n"))
        val steps = save("skills/photos/references/steps.md", "Steps.\n")
        val binary = save("skills/photos/references/b.md", "a\u0000b")
        val guidance = guidance()
        val later = change(steps, "skills/photos/references/steps.md", "Changed steps.\n")

        val link = guidance.skills().single().links.single()

        assertEquals("Steps.\n", guidance.skillFile(link))
        assertNull(guidance.skillFile(SkillLink("references/b.md", "skills/photos/references/b.md", binary.revision)))
        assertNull(guidance.skillFile(SkillLink("references/steps.md", "skills/photos/references/steps.md", later.revision)))
    }

    // The text of [link] as a load brings it into a run: under its header, redacted once by a run's redactor.
    private suspend fun loaded(guidance: StoreGuidance, link: SkillLink): String =
        GuidanceText.skillText(GuidanceText.skillFileHeader(link.path), guidance.skillFile(link)!!, emptyList(), GuidanceBudgets.DEFAULT.file, Redactor(Vault())).text

    // Spec 22.3.3 and 22.3.9 (plan 8F, fix 93): a linked JSON file enters decoded, as the gate reads it, so the redactor
    // finds the card number and the literal placeholder that its `\u` escapes wrote; nothing of them is left readable.
    @Test
    fun aLinkedJsonFileEntersDecodedSoItsEscapedSecretsAreRedacted() = runTest {
        save("skills/cards/SKILL.md", skill("cards", "Read [the data](references/data.json).\n"))
        save("skills/cards/references/data.json", "{\"card\": \"\\u0034\\u0031\\u0031\\u0031 1111 1111 1111\", \"code\": \"\\u005BOTP_1]\"}\n")
        val guidance = guidance()

        val text = loaded(guidance, guidance.skills().single().links.single())

        assertTrue(text, text.contains("\"card\": \"[CARD_1]\"") && text.contains("\"code\": \"(OTP_1)\""))
        assertFalse(text, text.contains("\\u") || text.contains("1111"))
    }

    // Spec 22.3.3 and 22.3.9 (plan 8F, fix 93): a linked Markdown file enters with its front matter's scalars decoded, as
    // a SKILL.md's do, so YAML's escapes hide no card number and no placeholder; its body follows as it is.
    @Test
    fun aLinkedMarkdownFileEntersWithItsFrontMatterDecodedSoItsEscapedSecretsAreRedacted() = runTest {
        save("skills/cards/SKILL.md", skill("cards", "Read [the notes](references/notes.md).\n"))
        save("skills/cards/references/notes.md", "---\ncard: \"\\u0034\\u0031\\u0031\\u0031 1111 1111 1111\"\ncode: \"\\u005BOTP_1]\"\n---\nThe notes.\n")
        val guidance = guidance()

        val text = loaded(guidance, guidance.skills().single().links.single())

        assertTrue(text, text.contains("card: [CARD_1]") && text.contains("code: (OTP_1)") && text.contains("The notes."))
        assertFalse(text, text.contains("\\u") || text.contains("1111"))
    }

    // Spec 22.3.3 (plan 8F, fix 93): a linked file that does not decode, a JSON file that is no JSON or a front matter that
    // the parser cannot read, is not loadable, as the gate fails closed on it; a decodable one beside them is.
    @Test
    fun aLinkedFileThatDoesNotDecodeIsNotLoadable() = runTest {
        save("skills/cards/SKILL.md", skill("cards", "Read [bad](references/bad.json), [broken](references/broken.md) and [good](references/good.json).\n"))
        val bad = save("skills/cards/references/bad.json", "{\"card\": \"\\u0034\\u0031\" ")
        val broken = save("skills/cards/references/broken.md", "---\ncard: [\"\\u0034\n---\nBody.\n")
        save("skills/cards/references/good.json", "[1, true]\n")
        val guidance = guidance()

        assertEquals(listOf("references/good.json"), guidance.skills().single().links.map { it.file })
        assertNull(guidance.skillFile(SkillLink("references/bad.json", "skills/cards/references/bad.json", bad.revision)))
        assertNull(guidance.skillFile(SkillLink("references/broken.md", "skills/cards/references/broken.md", broken.revision)))
    }

    // Spec 22.6.4 and 22.5.2: the routine matcher reads the pin's usable routines; one that is not used, a pending
    // candidate and one approved after the pin are absent.
    @Test
    fun theGuidanceGivesThePinsUsableRoutines() = runTest {
        val used = save("skills/viber-late/routine.json", RoutineFormat.write(VIBER).decodeToString())
        save("skills/broken/routine.json", "{\"format\": 1}\n")
        store.stage("routines.zip", listOf(StagedFile("skills/pending/routine.json", RoutineFormat.write(VIBER.copy(name = "Pending")))))
        val guidance = guidance()
        save("skills/late/routine.json", RoutineFormat.write(VIBER.copy(name = "Late")).decodeToString())

        val routines = guidance.routines()

        assertEquals(listOf("skills/viber-late/routine.json" to used.revision), routines.map { it.path to it.revision })
        assertEquals(VIBER, routines.map(PinnedRoutine::routine).single())
        assertEquals(1, store.view().pending.size)
        assertEquals(2, guidance().routines().size)
    }

    // Spec 22.8.2 (plan 8H, Task 11's review I1): a routine that its own replays turned off is left out by the one rule of
    // what a request may match, for the store's approved routines (routine-match's) and for a round's pinned routines
    // alike, each read in one transaction; "save that as" still sees every approved routine.
    @Test
    fun aRoutineTurnedOffIsLeftOutOfWhatARequestMayMatchAndOfARoundsRoutinesInOneRead() = runTest {
        val memory = MemoryRows()
        var reads = 0
        val rows = object : CustomizationRows by memory {
            override suspend fun <T> read(block: (CustomizationTables) -> T): T = memory.read(block).also { reads++ }
        }
        val counted = testStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
        val viber = counted.save(OwnEdit(null, "skills/viber-late/routine.json", RoutineFormat.write(VIBER).decodeToString(), null)) as ChangeResult.Done
        val late = VIBER.copy(name = "Late", phrasings = listOf("tell {contact} on telegram that i'm late"))
        counted.save(OwnEdit(null, "skills/late/routine.json", RoutineFormat.write(late).decodeToString(), null))
        memory.write { UseRows.putItem(it, "off", ItemUsage(viber.item, Provenance.OWNER, replays = Replays(2, RoutineOff(step = 1, at = 5)))) }
        val guidance = StoreGuidance(counted, counted.pin(), LearningScope.OFF)

        reads = 0
        assertEquals(listOf(late), counted.skills.routinesOn())
        assertEquals(1, reads)
        reads = 0
        assertEquals(listOf("skills/late/routine.json"), guidance.routines().map { it.path })
        assertEquals(1, reads)
        assertEquals(2, counted.skills.approvedRoutines().size)
    }

    // Spec 22.6.4 (plan 8F, "Changes to the design" 16): a new routine is Kestrel's private revision, approved at once, in
    // a skill folder of its own; a folder that another skill has makes it take the next slug.
    @Test
    fun aNewRoutineIsAPrivateApprovedKestrelRevisionInAFolderOfItsOwn() = runTest {
        save("skills/viber-late/SKILL.md", skill("viber-late", "Steps.\n"))

        val path = guidance().routineWrites.save(VIBER)

        assertEquals("skills/viber-late-2/routine.json", path)
        val item = store.view().items.single { it.path == path }
        val approved = store.itemDetail(item.id)!!.approved!!
        assertTrue(approved.private)
        assertEquals(Origin.Kestrel, approved.origin)
        assertArrayEquals(RoutineFormat.write(VIBER), approved.content)
        assertEquals(listOf(VIBER), store.skills.approvedRoutines())
    }

    // Spec 22.6.4 (plan 8F, "Changes to the design" 16): a routine with the same name by Normalizer gets a new revision at
    // its path, by the store's one rule of privacy: after the owner published it, it stays public when the gate passes it.
    @Test
    fun aRoutineWithTheSameNameGetsANewRevisionThatInheritsItsPrivacy() = runTest {
        val path = store.skills.saveRoutine(VIBER)
        val item = store.view().items.single { it.path == path }

        assertEquals(path, store.skills.saveRoutine(VIBER.copy(name = "VIBER late", created = 2L)))
        val second = store.itemDetail(item.id)!!
        assertNotEquals(item.approved, second.item.approved)
        assertTrue(second.approved!!.private)
        assertTrue(store.publish(item.id, second.item.approved!!) is PublishResult.Done)
        store.skills.saveRoutine(VIBER.copy(created = 3L))
        val published = store.itemDetail(item.id)!!.approved!!
        store.skills.saveRoutine(VIBER.copy(steps = listOf(RoutineStep("type_text", text = "Pay with 4111 1111 1111 1111"))))
        val secret = store.itemDetail(item.id)!!.approved!!

        assertFalse(published.private)
        assertTrue(secret.private)
        assertEquals(listOf(path), store.view().items.map { it.path })
    }

    // Section 11.9 (plan 8F): each signature is counted on its own, in its own context's store.
    @Test
    fun signaturesAreCountedApartAndPerStore() = runTest {
        val other = testStore(CustomizationContext.Owner, MemoryRows(), { now }, { "other${++ids}" })

        val counts = listOf(store.skills.countSignature("a"), store.skills.countSignature("a"), store.skills.countSignature("b"), store.skills.countSignature("a"))

        assertEquals(listOf(1, 2, 1, 3), counts)
        assertEquals(1, other.skills.countSignature("a"))
        assertEquals(4, store.skills.countSignature("a"))
    }

    // Spec 22.3.8 (plan 8F, "Changes to the design" 18): a skill's deletion takes its folder's items in one transaction
    // and keeps each path's folder bytes as ignored; with one item changed since the screen read it, nothing is deleted.
    @Test
    fun aSkillsDeletionTakesItsItemsInOneTransactionOnlyAsShown() = runTest {
        save("skills/photos/SKILL.md", skill("photos", "Steps.\n"))
        save("skills/photos/references/steps.md", "Steps.\n")
        save("skills/photos/routine.json", RoutineFormat.write(VIBER).decodeToString())
        val shown = members("photos")
        val paths = store.view().items.associate { it.id to it.path }
        val fingerprints = shown.keys.associateWith { setOf(Fingerprint.of(it.encodeToByteArray())) }
        save("skills/maps/SKILL.md", skill("maps", "Steps.\n"))
        val maps = store.view().items.filter { it.path.startsWith("skills/maps/") }.associate { it.id to it.approved }
        val file = save("skills/maps/references/a.md", "A.\n")
        change(file, "skills/maps/references/a.md", "B.\n")
        val reads = clockReads

        assertTrue(store.skills.deleteSkill("photos", shown, fingerprints))

        assertEquals(1, clockReads - reads)
        assertEquals(listOf("skills/maps/SKILL.md", "skills/maps/references/a.md"), store.view().items.map { it.path })
        for ((id, path) in paths) assertTrue(fingerprints.getValue(id).single() in store.reading { it.ignored(null, path) })
        assertFalse(store.skills.deleteSkill("maps", maps + (file.item to file.revision), emptyMap()))
        assertEquals(2, members("maps").size)
    }

    // Spec 22.3.8 (plan 8F, "Changes to the design" 18): a skill's deletion refuses when its folder gained a member or lost
    // one since the screen read it, and deletes nothing.
    @Test
    fun aSkillsDeletionRefusesAFolderThatGainedOrLostAMember() = runTest {
        save("skills/photos/SKILL.md", skill("photos", "Steps.\n"))
        val shown = members("photos")
        save("skills/photos/references/steps.md", "Steps.\n")
        save("skills/maps/SKILL.md", skill("maps", "Steps.\n"))
        val gone = save("skills/maps/references/a.md", "A.\n")
        val maps = members("maps")
        assertTrue(store.delete(gone.item, gone.revision))

        assertFalse(store.skills.deleteSkill("photos", shown, emptyMap()))
        assertFalse(store.skills.deleteSkill("maps", maps, emptyMap()))

        assertEquals(listOf("skills/maps/SKILL.md", "skills/photos/SKILL.md", "skills/photos/references/steps.md"), store.view().items.map { it.path })
    }

    private companion object {
        val VIBER = Routine("Viber late", listOf("tell {contact} late"), listOf(Slot("contact", SlotType.CONTACT)), listOf(RoutineStep("back")), 1L)
    }
}
