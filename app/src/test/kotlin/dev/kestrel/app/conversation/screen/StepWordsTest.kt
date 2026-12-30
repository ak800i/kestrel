package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.loop.StepResult
import dev.kestrel.agent.tools.Tools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The steps in the owner's words (spec 22.2.1). */
class StepWordsTest {
    private fun step(tool: String, line: String, status: RowStatus = RowStatus.DONE) = StepWords.of(tool, "Result (step 4): $line", status)

    @Test
    fun aStepSaysWhatKestrelDidWithoutTheModelsVocabulary() {
        assertEquals("Tapped \"Send\"", step("tap", "tapped \"Send\" (Button) → another screen: \"Ana → Mila\".").what)
        assertEquals("Typed into \"Title\"", step("type_text", "typed into \"Title\" (EditText) → the target changed.").what)
        assertEquals("Set \"Brightness\" to 30 %", step("set_slider", "set \"Brightness\" (SeekBar) to 30 % → it shows 30 %.").what)
        assertEquals("Opened Viber", step("open_app", "opened Viber → another screen.").what)
        assertEquals("Searched the web: trains to Budapest", step("web_search", "web_search trains to Budapest → ok (8 items).").what)
        assertEquals("Opened a new calendar event: Dinner, 4 December at 20:00", step("create_event", "create_event Dinner, 2026-12-04T20:00 → ok (1 item).").what)
        assertEquals("Read the notifications", step("list_notifications", "list_notifications → ok (3 items).").what)
    }

    // The model gets more after a step's line, such as its checklist and its owner's instructions, and marked labels.
    @Test
    fun whatFollowsAStepsLineForTheModelIsLeftOut() {
        assertEquals("Tapped \"Ana Kovač\"", step("tap", "tapped \"AnaˆKovač\" (TextView) → another screen.\nStep 4 may mark c2 done.\nThe owner's instructions").what)
        assertEquals("Updated the plan", step("update_checklist", "checklist saved, 1 of 2 done (c1, c2).").what)
    }

    @Test
    fun aStepThatDidNotWorkSaysSoInAFewWords() {
        assertEquals("Tapped \"Save\"" to "didn't work", step("tap", "tapped \"Save\" (Button) → failed: the button is disabled.", RowStatus.FAILED).run { what to failed })
        assertEquals(null, step("tap", "tapped \"Save\" (Button) → nothing changed.").failed)
        assertEquals("not allowed by the safety check", step("open_app", "opened Banka → refused: it is protected.", RowStatus.REFUSED).failed)
    }

    @Test
    fun aStepOfTheOwnerIsNotTakenForKestrels() {
        assertEquals("You did this step", step("tap", StepResult.OWNER_DID_IT).what)
    }

    @Test
    fun aStepThatWasNotAllowedIsNotSaidAsDone() {
        assertEquals("Didn't tap \"Pay\"", StepWords.undone("Tapped \"Pay\""))
        assertEquals("Didn't open Banka", StepWords.undone("Opened Banka"))
        assertEquals("Tried to read a web page: mav.hu", StepWords.tried("Read a web page: mav.hu"))
        for (tool in Tools.ALL.map { it.name }) {
            val said = StepWords.undone(StepWords.of(tool, null, RowStatus.DONE).what)
            assertTrue("$tool: $said", said.startsWith("Didn't ") && !said.substringAfter("Didn't ").substringBefore(' ').endsWith("ed"))
        }
    }

    // Each tool that the model may call has its own words, so that no tool's name reaches the screen.
    @Test
    fun everyToolHasItsWords() {
        val unnamed = StepWords.of("a tool of a later version", null, RowStatus.DONE).what
        for (tool in Tools.ALL.map { it.name }) {
            val said = step(tool, "$tool → ok (1 item).")
            assertTrue("$tool: ${said.what}", said.what != unnamed && tool.replace('_', ' ') !in said.what.lowercase().split(": ").drop(1))
        }
    }
}
