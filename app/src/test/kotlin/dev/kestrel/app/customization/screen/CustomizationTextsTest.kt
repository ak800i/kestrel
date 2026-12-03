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
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.review.Notice
import dev.kestrel.customization.store.CandidateKind
import dev.kestrel.customization.store.CandidateSummary
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.transfer.LeftOutReason
import dev.kestrel.safety.SecretKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen's sentences (spec 22.3.3, 22.3.4 and 22.3.8; plan 8C). */
class CustomizationTextsTest {
    // Spec 22.3.3: the review says before an approval that a file stays in the encrypted store, and why.
    @Test
    fun theGateSaysWhatKeepsAFileInTheStore() {
        assertEquals(
            "This file holds what looks like a one-time code. Kestrel will keep it only in its encrypted store.",
            CustomizationTexts.gate(GateResult.Secret("OTP")),
        )
        assertEquals("This file holds what looks like a secret. Kestrel will keep it only in its encrypted store.", CustomizationTexts.gate(GateResult.Secret("LATER")))
        assertEquals(
            "This file holds a placeholder such as [OTP_1]. Kestrel will keep it only in its encrypted store.",
            CustomizationTexts.gate(GateResult.Placeholder),
        )
        assertEquals("Kestrel found no secret in it, so an export or a share may hold it.", CustomizationTexts.gate(GateResult.Passes))
        // Review of plan 8E's Task 2: a memory entry or a facts item can be what does not decode, not only the front matter.
        assertEquals(
            "Part of this file cannot be decoded, so Kestrel cannot tell what another app would read in it. Kestrel will keep it only in its encrypted store.",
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
            "Not used: its front matter on line 3: a key appears twice",
            CustomizationTexts.use(ItemRead.Instructions(InstructionsRead.NotUsed(NotUsedReason.FrontMatter(3, FrontMatterProblem.DUPLICATE_KEY)))),
        )
    }

    // Spec 22.3.4 and 22.3.8: an import's group and the reasons of the files that it left out.
    @Test
    fun groupsAndLeftOutFilesAreNamed() {
        assertEquals("Imported from skills-2026-12.zip, 4 files", CustomizationTexts.group(Origin.Import(2, "skills-2026-12.zip"), 4))
        assertEquals("a symbolic link", CustomizationTexts.leftOut(LeftOutReason.LINK))
        assertEquals("larger than 64 KB", CustomizationTexts.leftOut(LeftOutReason.TOO_LARGE))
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

    // Review round 2: once the memory is in the store, "Delete all customizations" deletes it with the learned routes; only
    // the domains that have not moved stay, and the folder's files stay (plan 8D).
    @Test
    fun theDeleteAllQuestionNamesTheMemoryAndTheRoutes() {
        val question = CustomizationTexts.DELETE_ALL_QUESTION

        assertTrue("every memory file" in question && "the routes that Kestrel learned" in question)
        assertTrue("Only the routines, the counts of finished tasks and the contacts that tasks found stay" in question)
        assertTrue(question.endsWith("The files in your folder stay."))
        assertFalse("The aliases, facts, route notes and routines stay" in question)
    }
}
