package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.TaskScope
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.Holding
import dev.kestrel.customization.folder.NotUsedKind
import dev.kestrel.customization.format.FrontMatterProblem
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.NotUsedReason
import dev.kestrel.customization.format.PathRefusal
import dev.kestrel.customization.format.RoutineProblem
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.format.TextRefusal
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.review.Notice
import dev.kestrel.customization.store.CandidateKind
import dev.kestrel.customization.store.CandidateSummary
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.transfer.LeftOutReason
import dev.kestrel.safety.SecretKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The screen's sentences (spec 22.3.3, 22.3.4 and 22.3.8; plan 8C). */
class CustomizationTextsTest {
    // Spec 22.8.2, 22.3.4 and 22.3.8 (plan 8H, Task 9, behaviour 5): the Review tab's learning sentences carry their numbers
    // and names.
    @Test
    fun theLearningSentencesCarryTheirNumbersAndNames() {
        assertEquals("May be out of date: since it last helped, 3 tasks that used it failed", CustomizationTexts.outOfDate(3))
        assertEquals("May be out of date: since it last helped, 7 tasks that used it failed", CustomizationTexts.outOfDate(7))
        assertEquals("Routine 'Viber late' stopped: it failed twice at step 4", CustomizationTexts.stopped("Viber late", 4))
        assertEquals("Drafted skill Late to Ana, 2 files", CustomizationTexts.draftGroup("Late to Ana", 2))
        assertEquals("Drafted skill Late to Ana, 1 file", CustomizationTexts.draftGroup("Late to Ana", 1))
        assertEquals(CustomizationTexts.draftGroup("Late to Ana", 2), CustomizationTexts.group(Origin.Drafted("Late to Ana"), 2))
        assertEquals("Delete skills/late-to-ana/ in your file manager to remove the plain copies.", CustomizationTexts.removedPlainCopies("late-to-ana"))
        assertEquals("Approved 1 file. A routine with this name or these phrasings exists now.", CustomizationTexts.approvedAll(listOf(ChangeResult.Done("i", "r"), ChangeResult.Overlaps)))
    }

    // Spec 22.3.3: the review says before an approval that a file stays in the encrypted store, and why.
    @Test
    fun theGateSaysWhatKeepsAFileInTheStore() {
        assertEquals(
            "This file holds what looks like a one-time code. Kestrel will keep it only in its encrypted store.",
            CustomizationTexts.gate(GateResult.Secret("OTP")),
        )
        assertEquals("This file holds what looks like a secret. Kestrel will keep it only in its encrypted store.", CustomizationTexts.gate(GateResult.Secret("LATER")))
        assertEquals(
            "This file holds a stand-in for a private value, such as [OTP_1]. Kestrel will keep it only in its encrypted store.",
            CustomizationTexts.gate(GateResult.Placeholder),
        )
        assertEquals("Kestrel found no secret in it, so an export or a share may hold it.", CustomizationTexts.gate(GateResult.Passes))
        // Review of plan 8E's Task 2: a memory entry or a facts item can be what does not decode, not only the front matter.
        assertEquals(
            "Kestrel cannot read a part of this file, so it cannot tell what another app would read in it. Kestrel will keep it only in its encrypted store.",
            CustomizationTexts.gate(GateResult.Undecodable),
        )
    }

    // Plan 8E (review of Task 2): a facts item's path names its kind of file, for an import's or the folder's file that Kestrel refuses.
    @Test
    fun aStoreOnlyPathSaysWhatKindOfFileItIs() {
        val reason = "a kind of file that only Kestrel's encrypted store holds"

        assertEquals("Not used: $reason", CustomizationTexts.use(ItemRead.Instructions(InstructionsRead.NotUsed(NotUsedReason.Path(PathRefusal.STORE_ONLY)))))
        assertEquals("Not used: $reason", CustomizationTexts.notUsed(NotUsedKind.STORE_ONLY))
        assertEquals(reason, CustomizationTexts.leftOut(LeftOutReason.STORE_ONLY))
    }

    // Spec 22.3.4: what Kestrel noticed, never as a verdict, and how Kestrel uses a file.
    @Test
    fun noticesAndUsesNameWhatKestrelFound() {
        assertEquals("1 web address", CustomizationTexts.notice(Notice.Links(1)))
        assertEquals("2 phone numbers", CustomizationTexts.notice(Notice.Phones(2)))
        assertEquals("Words that ask for an action: send, pošalji", CustomizationTexts.notice(Notice.ActionWords(listOf("send", "pošalji"))))
        assertEquals(
            "Only in the app org.telegram.*; for calendar tasks; with Ana",
            CustomizationTexts.applies(Applies.Scoped(listOf(GuidanceScope.App("org.telegram.*"), GuidanceScope.Task(TaskScope.CALENDAR), GuidanceScope.Contact("Ana")))),
        )
        assertEquals(
            "Not used: the settings at its top, between the --- lines, at line 3: one of them appears twice",
            CustomizationTexts.use(ItemRead.Instructions(InstructionsRead.NotUsed(NotUsedReason.FrontMatter(3, FrontMatterProblem.DUPLICATE_KEY)))),
        )
    }

    // Spec 22.3.7: the review and the lists name a file in words; its path stands below.
    @Test
    fun aFileIsNamedByWhatItIs() {
        assertEquals("viber (instructions)", CustomizationTexts.fileTitle("instructions/apps/viber.instructions.md"))
        assertEquals("kestrel-instructions (instructions)", CustomizationTexts.fileTitle("instructions/kestrel-instructions.md"))
        assertEquals("Ana (memory)", CustomizationTexts.fileTitle("memory/Ana.md"))
        assertEquals("late (skill)", CustomizationTexts.fileTitle("skills/late/SKILL.md"))
        assertEquals("late (routine)", CustomizationTexts.fileTitle("skills/late/routine.json"))
        assertEquals("steps.md, a file of the skill late", CustomizationTexts.fileTitle("skills/late/references/steps.md"))
        assertEquals("notes.txt", CustomizationTexts.fileTitle("notes.txt"))
    }

    // Spec 22.3.7: the screen speaks of what its owner sees and does, not of how Kestrel is built.
    @Test
    fun noSentenceNeedsKnowledgeOfHowKestrelIsBuilt() {
        val constants = CustomizationTexts::class.java.declaredFields.filter { it.type == String::class.java }.map { it.isAccessible = true; it.get(null) as String }
        val problems = FrontMatterProblem.entries.map { CustomizationTexts.notUsed(NotUsedReason.FrontMatter(2, it)) } +
            RoutineProblem.entries.map(CustomizationTexts::routineProblem) + PathRefusal.entries.map { CustomizationTexts.notUsed(NotUsedReason.Path(it)) } +
            TextRefusal.entries.map { CustomizationTexts.notUsed(NotUsedReason.Text(it)) } + NotUsedKind.entries.map(CustomizationTexts::notUsed) +
            LeftOutReason.entries.map(CustomizationTexts::leftOut) +
            listOf(NotUsedReason.NoScope, NotUsedReason.Unreachable, NotUsedReason.Scope("x"), NotUsedReason.Field("name"), NotUsedReason.MultiLine("name")).map(CustomizationTexts::notUsed)
        val uses = listOf(Applies.Always, Applies.OnDemand).map(CustomizationTexts::applies) + listOf(true, false).map { CustomizationTexts.use(ItemRead.SkillFile(it)) }
        val notices = listOf(Notice.Escapes(1), Notice.Datamarks(2), Notice.AllowedTools(listOf("Read")), Notice.Gate(GateResult.Placeholder), Notice.Gate(GateResult.Undecodable)).map(CustomizationTexts::notice)
        val sentences = constants + problems + uses + notices + CustomizationTexts.stopped("Late", 1) + CustomizationTexts.outOfDate(3) + CustomizationTexts.unreadable(2)
        assertTrue("${sentences.size}", sentences.size > 100)

        for (word in listOf("front matter", "the model", "NUL", "Shadowed", "links to it", "always-on", "replay", "decode", "stored row", "placeholder", "datamark")) {
            assertEquals(word, emptyList<String>(), sentences.filter { word in it })
        }
    }

    // Spec 22.3.4 and 22.3.8: an import's group and the reasons of the files that it left out.
    @Test
    fun groupsAndLeftOutFilesAreNamed() {
        assertEquals("Imported from skills-2026-12.zip, 4 files", CustomizationTexts.group(Origin.Import(2, "skills-2026-12.zip"), 4))
        assertEquals("a symbolic link", CustomizationTexts.leftOut(LeftOutReason.LINK))
        assertEquals("larger than Kestrel reads: 64 KB, 128 KB for a skill's other files and 256 KB for routine.json", CustomizationTexts.leftOut(LeftOutReason.TOO_LARGE))
    }

    // Spec 22.4.2's table, word for word.
    @Test
    fun eachStateSaysWhatToDo() {
        fun said(state: FolderState, unreachable: Boolean = false) =
            CustomizationTexts.state(FolderStatus(state, unreachable, emptyMap(), emptyList(), 0, readmeIncomplete = false))

        assertEquals("Kestrel can't write to this folder. Choose it again or choose another.", said(FolderState.READ_ONLY))
        assertEquals("Choose the folder again.", said(FolderState.REVOKED))
        assertEquals("Kestrel's folder is missing. Your approved files still work.", said(FolderState.MISSING))
        assertEquals("Kestrel can't reach its folder right now.", said(FolderState.UNAVAILABLE, unreachable = true))
        assertEquals(null, said(FolderState.UNAVAILABLE))
        assertEquals(
            "A newer version of memory/owner.md is in memory/owner.kestrel.md. Replace the old file with it in your file manager.",
            CustomizationTexts.holding(Holding.InCopy("memory/owner.kestrel.md"), "memory/owner.md"),
        )
        assertEquals(
            "memory/owner.kestrel.md holds an older version. Delete it, and Kestrel will put the newest one there.",
            CustomizationTexts.holding(Holding.OlderCopy("memory/owner.kestrel.md"), "memory/owner.md"),
        )
    }

    // Spec 22.4.3, 22.4.5 and 22.3.3: a folder's candidate says what it is and, for a secret, what to do.
    @Test
    fun aFoldersCandidateSaysWhatItIs() {
        fun summary(kind: CandidateKind, source: String? = null, gate: GateResult = GateResult.Passes) =
            CandidateSummary("c", "i", "instructions/a.instructions.md", Origin.Folder, null, gate, 0, "f", "b", kind, source)

        assertEquals("Deleted in the folder", CustomizationTexts.candidate(summary(CandidateKind.DELETION)))
        assertEquals(
            "An incomplete copy that Kestrel was writing; delete it in your file manager",
            CustomizationTexts.candidate(summary(CandidateKind.INCOMPLETE_COPY)),
        )
        assertEquals(
            "Changed in instructions/a.instructions.kestrel.md",
            CustomizationTexts.candidate(summary(CandidateKind.CHANGE, "instructions/a.instructions.kestrel.md")),
        )
        assertEquals(
            "This file holds what looks like a one-time code. Delete it in your file manager.",
            CustomizationTexts.candidate(summary(CandidateKind.CHANGE, gate = GateResult.Secret(SecretKind.OTP.tag))),
        )
    }

    // Plan 8E: the facts item's title, and a refusal in the owner's words.
    @Test
    fun theFactsItemsTitleAndARefusalsWords() {
        assertEquals("Saved before 1.2.0", CustomizationTexts.SAVED_BEFORE)
        assertEquals("Kestrel did not change it: an entry is one line.", CustomizationTexts.memoryRefused(MemoryRefusal.NOT_ONE_LINE))
    }

    // Review round 2: once the memory is in the store, "Delete all customizations" deletes it with the learned routes, and
    // the folder's files stay (plan 8D).
    @Test
    fun theDeleteAllQuestionNamesTheMemoryAndTheRoutes() {
        val question = CustomizationTexts.DELETE_ALL_QUESTION

        assertTrue("every memory file" in question && "the routes that Kestrel learned" in question)
        assertTrue(question.endsWith("The files in your folder stay."))
        assertFalse("The aliases, facts, route notes and routines stay" in question)
    }

    // Plan 8F (spec 22.3.8): with the routines in the store, "Delete all customizations" names the skills, the routines and
    // the counts of finished tasks, and leaves nothing to a "Delete all memory", which no text of Kestrel's names any more.
    @Test
    fun theDeleteAllQuestionNamesTheSkillsRoutinesAndCountsAndNoTextNamesDeleteAllMemory() {
        val question = CustomizationTexts.DELETE_ALL_QUESTION

        assertTrue(question, "every skill and routine" in question && "the counts of finished tasks" in question)
        assertFalse(question, "stay:" in question)
        val strings = File("src/main/res/values/strings.xml").readText()
        assertTrue("<string name=\"customizations_title\">" in strings)
        for (text in listOf(question, strings)) assertFalse("delete all memory" in text.lowercase())
    }

    // Plan 8F, Task 1: a file keeps its kind among all five kinds; each new reason of a file that Kestrel does not use is
    // said, in the folder, an import and the list; and the review says what it noticed in a skill's or a routine's file.
    @Test
    fun theSkillsKindsReasonsAndNoticesAreSaid() {
        assertEquals(
            "A file keeps its kind: instructions, for example, can't become memory or a part of a skill. Make a new file instead.",
            CustomizationTexts.change(ChangeResult.KindChanged),
        )
        val outside = "a skill's files are in its own folder, skills/<name>/"
        val name = "a skill's folder name has only a-z, 0-9 and single hyphens, at most 64, and no hyphen at its start or end"
        assertEquals("Not used: $outside", CustomizationTexts.notUsed(NotUsedKind.NOT_SKILL))
        assertEquals("Not used: $name", CustomizationTexts.notUsed(NotUsedKind.SKILL_NAME))
        assertEquals(outside, CustomizationTexts.leftOut(LeftOutReason.NOT_SKILL))
        assertEquals(name, CustomizationTexts.leftOut(LeftOutReason.SKILL_NAME))
        assertEquals("Not used: $outside", CustomizationTexts.use(ItemRead.Skill(SkillRead.NotUsed(NotUsedReason.Path(PathRefusal.NOT_SKILL)))))
        assertEquals("Not used: its name is not its folder's name", CustomizationTexts.use(ItemRead.Skill(SkillRead.NotUsed(NotUsedReason.SkillName))))
        assertEquals("Not used: neither you nor Kestrel can start it", CustomizationTexts.use(ItemRead.Skill(SkillRead.NotUsed(NotUsedReason.Unreachable))))
        assertEquals(
            "Not used: its format is not one that this version of Kestrel reads",
            CustomizationTexts.use(ItemRead.Routine(RoutineRead.NotUsed(RoutineProblem.FORMAT))),
        )
        for (problem in RoutineProblem.entries) {
            assertEquals(CustomizationTexts.routineProblem(problem), CustomizationTexts.notUsed(NotUsedReason.Routine(problem)))
        }
        assertEquals(RoutineProblem.entries.size, RoutineProblem.entries.map(CustomizationTexts::routineProblem).distinct().size)
        assertEquals("Kept with the skill, but Kestrel does not read it", CustomizationTexts.use(ItemRead.SkillFile(loadable = false)))
        assertEquals("Kestrel reads it when the skill's main file, SKILL.md, points to it", CustomizationTexts.use(ItemRead.SkillFile(loadable = true)))
        assertEquals("The skill's other 2 files: references/a.md, scripts/run.sh", CustomizationTexts.notice(Notice.SkillFiles(listOf("references/a.md", "scripts/run.sh"))))
        assertEquals(
            "It asks for tools (allowed-tools): Bash Read. Kestrel ignores that: a file can't allow Kestrel anything.",
            CustomizationTexts.notice(Notice.AllowedTools(listOf("Bash", "Read"))),
        )
        assertEquals("Version 1.2 → 1.3", CustomizationTexts.notice(Notice.Version("1.2", "1.3")))
        assertEquals("Scripts are kept but never run.", CustomizationTexts.notice(Notice.Scripts))
        assertEquals("Its steps: 1. Open Viber. 2. Go back.", CustomizationTexts.notice(Notice.RoutineSteps(listOf("Open Viber.", "Go back."))))
    }
}
