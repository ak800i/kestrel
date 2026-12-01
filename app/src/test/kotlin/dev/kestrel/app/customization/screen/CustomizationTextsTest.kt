package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.TaskScope
import dev.kestrel.customization.format.FrontMatterProblem
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.NotUsedReason
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.review.Notice
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.transfer.LeftOutReason
import org.junit.Assert.assertEquals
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
            CustomizationTexts.use(InstructionsRead.NotUsed(NotUsedReason.FrontMatter(3, FrontMatterProblem.DUPLICATE_KEY))),
        )
    }

    // Spec 22.3.4 and 22.3.8: an import's group and the reasons of the files that it left out.
    @Test
    fun groupsAndLeftOutFilesAreNamed() {
        assertEquals("Imported from skills-2026-12.zip, 4 files", CustomizationTexts.group(Origin.Import(2, "skills-2026-12.zip"), 4))
        assertEquals("a symbolic link", CustomizationTexts.leftOut(LeftOutReason.LINK))
        assertEquals("larger than 64 KB", CustomizationTexts.leftOut(LeftOutReason.TOO_LARGE))
    }
}
