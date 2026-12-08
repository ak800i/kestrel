package dev.kestrel.customization.skills

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.customization.format.NotUsedReason
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineText
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.review.DiffKind
import dev.kestrel.customization.review.Notice
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.customization.transfer.ImportChecks
import dev.kestrel.customization.transfer.ImportEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/** The skill folders as the Skills tab shows them, a skill's share and an import over a skill (main spec 22.3.7, 22.3.8, 22.6.1 and 22.6.5; plan 8F, Task 7). */
class SkillFoldersTest {
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L }, { "id${++ids}" })

    private suspend fun save(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private fun skill(name: String, body: String, fields: String = "") = "---\nname: $name\ndescription: The $name skill.\n$fields---\n$body"

    // Spec 22.3.7 and 22.6.1: each skill folder groups its active items by name, with its SKILL.md's head, each file's state
    // (a linked text loads, an unlinked text does not, an image is kept, a script is never run, a SKILL.md that is not used
    // says why), each file's lock, and its routine's phrasings and readable steps; a routine-only folder has no head.
    @Test
    fun theFoldersGroupTheirItemsWithTheHeadTheFilesStatesAndTheRoutine() = runTest {
        save("instructions/travel.instructions.md", "---\ndescription: Trips.\n---\nTrips.\n")
        save("skills/photos/SKILL.md", skill("photos", "Read [the steps](references/steps.md) and [run](scripts/run.sh).\n", "metadata:\n  version: \"2.1\"\n"))
        save("skills/photos/references/steps.md", "Steps.\n")
        save("skills/photos/notes.txt", "Notes.\n")
        save("skills/photos/assets/a.png", "PNG\u0000")
        save("skills/photos/scripts/run.sh", "echo hi\n")
        store.commitKestrel(OwnEdit(null, "skills/photos/references/mine.md", "Mine.\n", null), Privacy.PRIVATE, LineOrigin.OWNER)
        save("skills/photos/routine.json", RoutineFormat.write(VIBER).decodeToString())
        save("skills/broken/SKILL.md", skill("other-name", "Never read.\n"))
        save("skills/viber-late/routine.json", RoutineFormat.write(VIBER.copy(name = "Viber late two")).decodeToString())

        val folders = store.skills.folders()

        assertEquals(listOf("broken", "photos", "viber-late"), folders.map { it.name })
        val (broken, photos, routineOnly) = folders
        assertNull(broken.head)
        assertEquals(NotUsedReason.SkillName, broken.notUsed)
        assertEquals(listOf("skills/broken/SKILL.md" to FileState.NOT_USED), broken.files.map { it.path to it.state })
        assertEquals(listOf("photos", "The photos skill.", "2.1"), photos.head!!.let { listOf(it.name, it.description, it.version) })
        assertNull(photos.notUsed)
        assertEquals(
            listOf(
                "skills/photos/SKILL.md" to FileState.LOADABLE,
                "skills/photos/assets/a.png" to FileState.KEPT,
                "skills/photos/notes.txt" to FileState.NOT_LINKED,
                "skills/photos/references/mine.md" to FileState.NOT_LINKED,
                "skills/photos/references/steps.md" to FileState.LOADABLE,
                "skills/photos/routine.json" to FileState.LOADABLE,
                "skills/photos/scripts/run.sh" to FileState.SCRIPT,
            ),
            photos.files.map { it.path to it.state },
        )
        assertEquals(
            listOf(ItemKind.SKILL, ItemKind.SKILL_FILE, ItemKind.SKILL_FILE, ItemKind.SKILL_FILE, ItemKind.SKILL_FILE, ItemKind.ROUTINE, ItemKind.SKILL_FILE),
            photos.files.map { it.kind },
        )
        // The image's bytes are no text, so the gate keeps it private too; the file that Kestrel made private is locked.
        assertEquals(listOf("skills/photos/assets/a.png", "skills/photos/references/mine.md"), photos.files.filter { it.private }.map { it.path })
        val items = store.view().items.associate { it.path to (it.id to it.approved) }
        assertEquals(photos.files.map { items.getValue(it.path) }, photos.files.map { it.item to it.approved })
        assertEquals(listOf("Viber late", listOf("tell {contact} late"), RoutineText.steps(VIBER), null), photos.routine!!.let { listOf(it.name, it.phrasings, it.steps, it.notUsed) })
        assertNull(routineOnly.head)
        assertNull(routineOnly.notUsed)
        assertEquals("Viber late two", routineOnly.routine!!.name)
        assertEquals(listOf(FileState.LOADABLE), routineOnly.files.map { it.state })
    }

    // Spec 22.3.8 and 22.6.5: a skill's share holds its folder's approved files that the gate passes, at their paths in the
    // layout, and names each file that it left out with its reason: an image that is no text, and a private routine.
    @Test
    fun aSkillsSharePlanHoldsWhatPassesTheGateAndNamesWhatItLeftOut() = runTest {
        store.skills.saveRoutine(VIBER.copy(name = "Photos"))
        save("skills/photos/SKILL.md", skill("photos", "Read [the steps](references/steps.md).\n"))
        save("skills/photos/references/steps.md", "Steps.\n")
        save("skills/photos/assets/a.png", "PNG\u0000")
        save("skills/maps/SKILL.md", skill("maps", "Maps.\n"))

        val plan = store.skills.sharePlan("photos")

        assertEquals(listOf("skills/photos/SKILL.md", "skills/photos/references/steps.md"), plan.included.map { it.path })
        assertEquals(
            listOf("skills/photos/assets/a.png" to (GateResult.NotText to true), "skills/photos/routine.json" to (GateResult.Passes to true)),
            plan.leftOut.map { it.path to (it.gate to it.private) },
        )
    }

    // Spec 22.6.5 and 22.3.4: an import of a skill whose name exists stages candidates against the approved revisions, and
    // the review of its SKILL.md names the version change beside its diff.
    @Test
    fun anImportOfASkillThatExistsIsReviewedAgainstTheApprovedRevisionWithItsVersion() = runTest {
        val approved = save("skills/photos/SKILL.md", skill("photos", "Step one.\n", "metadata:\n  version: \"1.0\"\n"))
        val newer = skill("photos", "Step one.\nStep two.\n", "metadata:\n  version: \"2.0\"\n")
        val read = ImportChecks.read(listOf(entry("SKILL.md", newer), entry("references/a.md", "A.\n")))

        val staged = store.stage("photos.zip", read.files)

        assertEquals(listOf("skills/photos/SKILL.md", "skills/photos/references/a.md"), staged.staged)
        val candidate = store.view().pending.single { it.path == "skills/photos/SKILL.md" }
        assertEquals(approved.revision, candidate.base)
        val review = store.review(candidate.id)!!
        assertTrue(Notice.Version("1.0", "2.0") in review.notices)
        assertEquals(listOf("Step two."), review.diff.filter { it.kind == DiffKind.ADDED }.map { it.text }.filter { it.startsWith("Step") })
    }

    private fun entry(path: String, text: String) = ImportEntry(path) { ByteArrayInputStream(text.encodeToByteArray()) }

    private companion object {
        val VIBER = Routine("Viber late", listOf("tell {contact} late"), listOf(Slot("contact", SlotType.CONTACT)), listOf(RoutineStep("back")), 1L)
    }
}
