package dev.kestrel.app.settings

import dev.kestrel.app.conversation.screen.TaskState
import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityStoryTest {
    private fun log() = SampleLogs()

    private fun SampleLogs.parts(open: GoalPhase? = null) = ActivityStory.of(activity(), open)

    private fun SampleLogs.tasks(open: GoalPhase? = null) = parts(open).filterIsInstance<ActivityPart.Task>()

    private fun rawIds(parts: List<ActivityPart>): List<Long> = parts.flatMap { part ->
        when (part) {
            is ActivityPart.Task -> part.lines.flatMap { line -> line.raw.map(LogEntry<*>::id) }
            is ActivityPart.Note -> part.line.raw.map { it.id }.ifEmpty { listOf(part.line.key) }
        }
    }

    @Test
    fun everyEntryStandsBehindExactlyOneLineInTheOrderOfTheLog() {
        val log = SampleLogs.WEEK

        val shown = rawIds(log.parts())

        assertEquals(log.activity().map { it.id }.sorted(), shown.sorted())
        for (task in log.tasks()) assertEquals(task.lines.map { it.atMillis }.sorted(), task.lines.map { it.atMillis })
    }

    @Test
    fun aTaskSaysTheRequestItsEndAndWhatCameOfIt() {
        val task = SampleLogs.WEEK.tasks().single { it.request == "Send Ana the photos from last Saturday on Viber" }

        assertEquals(TaskState.DONE, task.state)
        assertEquals("I sent Ana Kovač 12 photos from Saturday on Viber.", task.said)
        assertEquals("7 steps, 16 s · asked you once · 1 problem on the way", ActivityWords.brief(task))
        val question = task.lines.single { it.asked }
        assertEquals("Asked you: Send 12 photos to Ana Kovač on Viber?" to "You said yes", question.words to question.note)
        assertEquals("Tapped \"Send\"", task.lines[task.lines.indexOf(question) + 1].words)
        val failed = task.lines.single { it.problem }
        assertEquals("Tried to tap \"Ana Kovač\"" to "Didn't work: the element is no longer on the screen.", failed.words to failed.note)
    }

    @Test
    fun aRefusalSaysWhatWasNotDoneAndWhy() {
        val task = SampleLogs.WEEK.tasks().single { it.state == TaskState.COULD_NOT }

        val refused = task.lines.single { it.problem }
        assertEquals("Didn't tap \"Pay\"", refused.words)
        assertEquals("Not allowed. This is a protected screen, where Kestrel never acts.", refused.note)
        assertEquals("The bank app's payment page is protected, so I can't pay the bill.", task.said)
    }

    @Test
    fun aTaskThatTheOwnerDeclinedNamesTheQuestion() {
        val task = SampleLogs.WEEK.tasks().single { it.request == "Delete the old invoices in Downloads" }

        assertEquals(TaskState.STOPPED, task.state)
        assertEquals("You said no to “Delete invoice-2024-03.pdf in Downloads? Nothing brings it back.”", task.said)
    }

    @Test
    fun anEndBecauseOfTheProviderSaysWhatWentWrong() {
        val task = log().task("2026-12-30T09:00:00", "Call Ana").asksModel("", error = "Timeout", status = 504).end("PROVIDER").tasks().single()

        assertEquals("Your AI provider did not answer in time.", task.said)
        assertTrue(task.lines.first().problem)
    }

    @Test
    fun aPausedTaskThatWentOnIsOneTask() {
        val task = SampleLogs.WEEK.tasks().single { it.request?.startsWith("Find the restaurant") == true }

        assertEquals(2, task.ids.size)
        assertEquals("4 steps, 9 s", ActivityWords.brief(task))
        assertEquals(listOf("Paused", "The task went on"), task.lines.map { it.words }.filter { it.startsWith("Paused") || it.startsWith("The task went") })
        assertEquals(TaskState.DONE, task.state)
    }

    @Test
    fun theSameWordsAfterAFinishedTaskAreANewTask() {
        val log = log().task("2026-12-30T09:00:00", "Call Ana").step("finish", "finish → ok.").end("FINISHED", "Done.")
            .task("2026-12-30T09:05:00", "Call Ana").step("finish", "finish → ok.").end("FINISHED", "Done.")

        assertEquals(2, log.tasks().size)
    }

    // Only the open task works still; the log itself cannot tell it from one that ended with Kestrel's process.
    @Test
    fun aTaskWithoutAnEndWorksOnlyWhileATaskIsOpen() {
        val log = log().task("2026-12-30T09:00:00", "Call Ana").step("open_app", "opened Phone → another screen.")
            .task("2026-12-30T09:05:00", "Call Mila").step("open_app", "opened Phone → another screen.").asksModel("tap {\"element\":2}")

        val (cut, working) = log.tasks(GoalPhase.ACTING)
        assertEquals(TaskState.WORKING, working.state)
        assertEquals("1 step so far", ActivityWords.brief(working))
        assertNull(cut.state)
        assertEquals("The log doesn't say how it ended. Kestrel was probably closed during the task.", cut.said)
        assertNull(log.tasks().last().state)
    }

    @Test
    fun aHeldTaskIsPausedWhileItIsOpenAndStoppedAfterwards() {
        val log = log().task("2026-12-30T09:00:00", "Call Ana").step("open_app", "opened Phone → another screen.").end("INTERRUPTED")

        assertEquals(TaskState.PAUSED, log.tasks(GoalPhase.INTERRUPTED).single().state)
        assertEquals(TaskState.STOPPED, log.tasks().single().state)
        assertEquals("It was interrupted, and you didn't continue it.", log.tasks().single().said)
    }

    @Test
    fun handOversAndTestModeSayWhatTheOwnerHasToKnow() {
        val lines = log().task("2026-12-30T09:00:00", "Buy the book").decided("tap", "payments", "HandOver(PAYMENT)")
            .done("tap", "The owner did this step by hand.").decided("tap", "sending", "Block", before = "Confirm").end("TEST_MODE").tasks().single().lines

        assertEquals(listOf("Left to you: the payment", "You did this step", "Stopped by test mode", "The task ended"), lines.map { it.words })
    }

    // The page reads the newest entries, so the oldest task on it can lack its beginning.
    @Test
    fun aTaskWhoseBeginningIsNotReadHasNoRequest() {
        val entries = SampleLogs.WEEK.activity()

        val parts = ActivityStory.of(entries.take(5))

        assertNull((parts.first() as ActivityPart.Task).request)
        assertEquals(entries.take(5).map { it.id }.sorted(), rawIds(parts).sorted())
    }

    @Test
    fun entriesOfNoTaskAreNotesAndOnlyAnOffersWordsHideTheirText() {
        val sentence = "Kestrel moved its memory into its store of customizations: 4 facts, 1 routine."
        val log = log().at("2026-12-30T09:00:00").note(sentence).note("It could not be read", ActivityKind.ERROR)
        for (offer in OfferNote.entries) log.note(offer.text)

        val lines = log.parts().map { (it as ActivityPart.Note).line }

        assertEquals(sentence to false, lines[0].words to lines[0].problem)
        assertTrue(lines[0].raw.isEmpty() && lines[1].problem)
        assertEquals(OfferNote.entries.map { it.text }, lines.drop(2).map { it.raw.single().event.text })
    }

    @Test
    fun aDayCountsTheOwnersTasksAndWhatDidNotGoWell() {
        val today = SampleLogs.WEEK.parts().filter { it.atMillis >= SampleLogs.wall("2026-12-30T00:00:00") }
        val draft = log().at("2026-12-30T09:00:00").draft("1", "draft_skill; in=1").parts()

        assertEquals("5 tasks · 1 not checked · 1 stopped · 1 couldn't be done", ActivityWords.day(today))
        assertNull(ActivityWords.day(draft))
    }
}
