package dev.kestrel.agent

import dev.kestrel.agent.loop.InkBox
import dev.kestrel.agent.port.Capture
import dev.kestrel.agent.port.CaptureTarget
import dev.kestrel.agent.port.FormattingTrace
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 11.6: Kestrel reads a list's red text and strikethrough on the phone, only where it may capture without asking, from
 * the boxes of eligible texts alone, and says where it did not read them.
 */
class ListFormattingTest {
    // A row of [texts] at [position]; the texts' tops are 210 + 200 × the row's place + 50 × the text's place.
    private data class Item(val position: Int, val texts: List<String>)

    @Test
    fun eachTextKeepsItsOwnMarksInEitherOrder() = runTest {
        val harness = harness(listOf(Item(0, listOf("Title A", "Date A")), Item(1, listOf("Date B", "Title B")), Item(2, listOf("Both", "Plain"))))
        harness.ink(
            "Title A" to struck, "Date A" to red, "Date B" to red, "Title B" to struck, "Both" to { box -> box.text(InkBox.RED).strike(InkBox.RED) },
        )

        harness.run(QUESTION)

        val result = harness.requestText(1)
        assertTrue(result, "Row 1: \"Title A\" [strikethrough] · \"Date A\" [red text]" in result)
        assertTrue(result, "Row 2: \"Date B\" [red text] · \"Title B\" [strikethrough]" in result)
        assertTrue(result, "Row 3: \"Both\" [red text, strikethrough] · \"Plain\"\n" in result)
        assertTrue(result, current(result).lines().any { "Title A" in it && it.endsWith("[strikethrough: \"Title A\"; red text: \"Date A\"]") })
    }

    @Test
    fun formattingThatWasNotReadIsNeverReportedAsAbsent() = runTest {
        val items = listOf(Item(0, listOf("Alpha")), Item(1, listOf("Beta")))
        val unapproved = harness(items, approved = false)
        unapproved.run(QUESTION)
        val unread = unapproved.requestText(1)
        assertTrue(unread, "Formatting (red text, strikethrough) was not read on this list" in unread)
        assertTrue(unread, "Rows whose formatting was not checked: 1, 2" in unread)
        assertFalse(unread, "no formatting detected" in unread)
        assertEquals(0, unapproved.eyes.captures)

        val failed = harness(items)
        failed.eyes.capture = Capture.NotNow("The screenshot failed.")
        failed.run(QUESTION)
        assertTrue(failed.requestText(1), "Rows whose formatting was not checked: 1, 2" in failed.requestText(1))

        val covered = harness(items) { button("Add", 470, left = 900, right = 1040) }
        covered.run(QUESTION)
        val partly = covered.requestText(1)
        assertTrue(partly, "Rows with no formatting detected: 1\n" in partly)
        assertTrue(partly, "Row 2: \"Beta\" [formatting not checked]" in partly)
        assertTrue(partly, current(partly).lines().any { "\"Beta\"" in it && it.endsWith("[formatting not checked]") })
        // Plan 9B's A75: the screen was read, but not every text on it, so the result may not say that every screen was.
        val line = partly.lines().single { it.startsWith("Formatting (red text, strikethrough)") }
        assertEquals(PARTLY_READ, line)
        // Without a merged list, the line counts the texts that stayed unchecked on the read's screens.
        val apart = harness(items, next = listOf(listOf(Item(5, listOf("Gamma")), Item(6, listOf("Delta"))))) { button("Add", 470, left = 900, right = 1040) }
        apart.run(QUESTION)
        val gap = apart.requestText(1)
        assertTrue(gap, "No merged list of rows: a page did not continue the rows before it without a gap." in gap)
        assertEquals(PARTLY_READ.replace("1 of 1 screens", "2 of 2 screens").replace("1 row stayed", "1 text stayed"), gap.lines().single { it.startsWith("Formatting (red text, strikethrough)") })
    }

    // The review of plan 9B: a read that needed only the rows' texts captured and read the formatting of every page, at least
    // 250 ms and a capture each. A read reads formatting only when its call asks for it, and says that it did not.
    @Test
    fun aReadOfTheTextAloneCapturesNothing() = runTest {
        val items = listOf(Item(0, listOf("Alpha")), Item(1, listOf("Beta")))
        val textOnly = call(
            "repeat", null, null, null,
            "list" to mapOf("label" to "Tasks"), "effect" to "read", "reason" to "read all", "category" to "reading",
        )
        val harness = harness(items, next = listOf(listOf(Item(1, listOf("Beta")), Item(2, listOf("Gamma")))), call = textOnly)

        harness.run(QUESTION)

        assertEquals(0, harness.eyes.captures)
        val result = harness.requestText(1)
        assertTrue(result, "Formatting (red text, strikethrough) was not read: this read asked for the text only" in result)
        assertTrue(result, "\"Gamma\"" in result)
    }

    @Test
    fun aReadThatEndsAtTheListsEndShowsItsLastPageMarkedOnceInTheNewestObservation() = runTest {
        val harness = harness(listOf(Item(0, listOf("One")), Item(1, listOf("Two"))), next = listOf(listOf(Item(1, listOf("Two")), Item(2, listOf("Three")))))
        harness.ink("Two" to red, "Three" to struck)

        val report = harness.run(QUESTION)

        val result = harness.requestText(1)
        assertTrue(result, "it stopped: list-end" in result)
        // Two screens, both looked at, with four texts, all checked, and three marks; the fake clock does not move.
        assertEquals("2/2/4/4/3/0", report.formatting.wire)
        assertTrue(result, pages(result).lines().any { "\"Two\"" in it && it.endsWith("[red text]") })
        assertTrue(result, current(result).lines().any { "\"Three\"" in it && it.endsWith("[strikethrough]") })
        assertTrue(result, "3 rows in reading order" in result)
        assertEquals(2, harness.eyes.captures)
    }

    // Plan 9B, TasksDueNextWeek: the pages of a read were named by the steps at which their screens were read, and the model
    // cited those steps for its checklist and its finish, which take only the read's own step. Each page names that step.
    @Test
    fun eachPageOfAReadNamesTheStepThatItsEvidenceIs() = runTest {
        val harness = harness(
            listOf(Item(0, listOf("One")), Item(1, listOf("Two"))),
            next = listOf(listOf(Item(1, listOf("Two")), Item(2, listOf("Three"))), listOf(Item(2, listOf("Three")), Item(3, listOf("Four")))),
        )

        harness.run(QUESTION)

        val result = harness.requestText(1)
        val step = Regex("Result \\(step (\\d+)\\): repeat read").find(result)!!.groupValues[1]
        val named = Regex("Page \\d+ of 3 of the read at step (\\d+);").findAll(pages(result)).map { it.groupValues[1] }.toList()
        assertEquals(listOf(step, step, step), named)
        assertFalse(result, "Earlier screen" in pages(result))
    }

    @Test
    fun aReadThatStopsAtItsCountReadsTheScreenThatItEndedOnAsTheNewestObservation() = runTest {
        val harness = harness(
            listOf(Item(0, listOf("One"))),
            next = listOf(listOf(Item(1, listOf("Two")))),
            call = read("count" to 1),
        )
        harness.ink("One" to red, "Two" to struck)

        harness.run(QUESTION)

        val result = harness.requestText(1)
        assertTrue(result, "it stopped: count" in result)
        assertTrue(result, pages(result).lines().any { "\"One\"" in it && it.endsWith("[red text]") })
        assertFalse(result, "\"Two\"" in pages(result))
        assertTrue(result, current(result).lines().any { "\"Two\"" in it && it.endsWith("[strikethrough]") })
        assertTrue(result, "2 rows in reading order" in result)
        assertEquals(2, harness.eyes.captures)
    }

    @Test
    fun aReadThatStopsAtItsStopTextReadsItsOnlyScreenOnce() = runTest {
        val harness = harness(listOf(Item(0, listOf("One")), Item(1, listOf("Stop here"))), call = read("stop_text" to "Stop here"))
        harness.ink("One" to red)

        harness.run(QUESTION)

        val result = harness.requestText(1)
        assertTrue(result, "it stopped: stop-text" in result)
        assertTrue(result, pages(result).isEmpty())
        assertTrue(result, current(result).lines().any { "\"One\"" in it && it.endsWith("[red text]") })
        assertTrue(result, "2 rows in reading order" in result)
        assertEquals(1, harness.eyes.captures)
    }

    @Test
    fun aReadThatMakesNoProgressCountsTheRowsOfItsLastScreenOnce() = runTest {
        val items = listOf(Item(0, listOf("One")), Item(1, listOf("Two")))
        val harness = harness(items, next = listOf(items), nextExtra = { text("Synced just now", 2250) })
        harness.ink("One" to red)

        harness.run(QUESTION)

        val result = harness.requestText(1)
        assertTrue(result, "it stopped: no-progress" in result)
        assertTrue(result, "2 rows in reading order" in result)
        assertTrue(result, current(result).lines().any { "\"One\"" in it && it.endsWith("[red text]") })
        assertEquals(2, harness.eyes.captures)
    }

    @Test
    fun aScreenWithoutATextToReadIsNeverCaptured() = runTest {
        val harness = harness(listOf(Item(0, emptyList()), Item(1, emptyList())))
        harness.run(QUESTION)
        assertEquals(0, harness.eyes.captures)
    }

    @Test
    fun aCaptureIsReadOnlyForTheWindowThatWasApproved() = runTest {
        val harness = harness(listOf(Item(0, listOf("Alpha"))))
        val other = ScreenBuilder("com.example.other", "Other", windowId = 7).apply { text("Other", 400) }.build()
        // Another app comes to the front for the capture and is gone again when Kestrel reads the tree after it.
        harness.eyes.front = { other }

        harness.run(QUESTION)

        assertEquals(listOf(CaptureTarget(1, APP)), harness.eyes.targets.distinct())
        assertTrue(harness.eyes.pixelBoxes.isEmpty())
        assertTrue(harness.requestText(1), "Formatting (red text, strikethrough) was not read on this list" in harness.requestText(1))
    }

    @Test
    fun noPixelOfABlockedPartIsRead() = privacy { harness ->
        harness.eyes.blocked = listOf(FORBIDDEN)
    }

    @Test
    fun noPixelOfAPasswordFieldIsRead() = privacy(extra = { field("Password", "", FORBIDDEN.top, password = true) })

    // Plan 9B's A71: a debug build's record keeps each reading's measurements, so that a misread mark can be explained
    // after the run, and only coordinates and counts: no text of the screen.
    @Test
    fun aDebugRecordTracesEachTextsBoxAndReadingWithoutItsText() = runTest {
        val harness = harness(listOf(Item(0, listOf("Alpha")), Item(1, listOf("Beta")))) { button("Add", 470, left = 900, right = 1040) }
        harness.ink("Alpha" to struck)

        harness.run(QUESTION)

        val trace = harness.traces.single()
        assertEquals(FormattingTrace.READ, trace.capture)
        assertEquals(listOf("read" to "seen strikethrough", "covered" to null), trace.boxes.map { it.outcome to it.ink?.decision })
        val alpha = trace.boxes.first().ink!!
        assertEquals(listOf(false), alpha.lines.map { it.cut })
        assertTrue(alpha.lines.single().longest > alpha.lines.single().rowInk.first())
        val json = Json.encodeToString(FormattingTrace.serializer(), trace)
        assertTrue(listOf("Alpha", "Beta", "Tasks", "Add").none { it in json })
    }

    @Test
    fun noPixelOfADataSensitiveTextIsRead() = privacy(sensitive = "Beta")

    @Test
    fun noPixelOverAMaskedTextIsRead() = privacy(extra = { text("Your code is 482193", FORBIDDEN.top) })

    @Test
    fun noPixelOfARedactedRowIsRead() = privacy(rows = listOf("Alpha", "Code 482193", "Gamma"))

    // Review of plan 9B's list formatting: a secret that a row splits across its texts, as a card number in four groups or a
    // code with one digit per text, is redacted as the row's whole text; no note may quote its parts beside the
    // placeholder, on a page of the read, in the newest observation or in the completion audit's evidence.
    @Test
    fun noNoteQuotesTheTextsOfARedactedEntry() = runTest {
        val rows = listOf(Item(0, listOf("Alpha")), Item(1, listOf("4111", "1111", "1111", "1111")), Item(2, listOf("Code", "4", "8", "2", "1", "9", "3")))
        val harness = Harness(
            tasks(rows),
            listOf(read(), call("finish", null, null, null, "summary" to "Read the list.", "evidence" to listOf(mapOf("step" to 1))), call("fail", null, null, null, "reason" to "Read only.")),
        )
        harness.screenshots.approvals += APP to ScriptedModel.INFO.providerId
        harness.ink("Alpha" to red)

        harness.run(QUESTION)

        val texts = (harness.model.requests + harness.model.audits).map(harness::text)
        assertEquals(1, harness.model.audits.size)
        assertTrue(texts.any { "Alpha" in it })
        for (part in listOf("\"4111\"", "\"1111\"", "\"4\"", "\"8\"", "\"9\"", "\"3\"", "4111 1111", "4 8 2 1 9 3")) {
            assertTrue("a part of a redacted row was quoted", texts.none { part in it })
        }
    }

    // The first capture's screen changes before Kestrel reads it, so only the second capture, of the changed screen that
    // the read ends on, is read: three boxes, not six.
    @Test
    fun noPixelOfAScreenThatChangedDuringTheCaptureIsRead() = privacy(forbidden = null, boxes = 3) { harness ->
        val changed = tasks(listOf(Item(0, listOf("Alpha")), Item(1, listOf("Changed")), Item(2, listOf("Gamma"))))
        harness.eyes.front = {
            harness.screen.current = changed
            changed
        }
    }

    // Review of plan 9B's list formatting: the screen changed during the capture, but no event had told Kestrel yet, so its
    // snapshot cache still gave the screen from before; the check after the capture reads the tree past every cache.
    @Test
    fun noPixelOfAScreenThatChangedWithoutAnEventYetIsRead() = privacy(forbidden = null, boxes = 0) { harness ->
        val changed = tasks(listOf(Item(0, listOf("Alpha")), Item(1, listOf("Changed")), Item(2, listOf("Gamma"))))
        harness.eyes.front = {
            harness.screen.unreported = changed
            harness.screen.current
        }
    }

    @Test
    fun noPixelIsReadUnderAnotherProvidersApproval() = privacy(forbidden = null, boxes = 0, approval = "another-provider")

    // A read of three rows whose second text lies in [forbidden], unless [rows] names other texts: no box that Kestrel
    // reads may touch it, and [boxes] boxes are read in all.
    private fun privacy(
        rows: List<String> = listOf("Alpha", "Beta", "Gamma"),
        forbidden: IntRect? = FORBIDDEN,
        boxes: Int = 2,
        approval: String = ScriptedModel.INFO.providerId,
        sensitive: String? = null,
        extra: ScreenBuilder.() -> Unit = {},
        setUp: (Harness) -> Unit = {},
    ) = runTest {
        val screen = tasks(rows.mapIndexed { index, text -> Item(index, listOf(text)) }, extra = extra).let { snapshot ->
            snapshot.copy(elements = snapshot.elements.map { if (sensitive != null && it.text == sensitive) it.copy(dataSensitive = true) else it })
        }
        val harness = Harness(screen, listOf(read(), call("fail", null, null, null, "reason" to "Read only.")))
        harness.screenshots.approvals += APP to approval
        setUp(harness)

        harness.run(QUESTION)

        assertTrue(harness.eyes.pixelBoxes.toString(), forbidden == null || harness.eyes.pixelBoxes.none { it.intersect(forbidden) != null })
        assertEquals(harness.eyes.pixelBoxes.toString(), boxes, harness.eyes.pixelBoxes.size)
    }

    private fun harness(
        items: List<Item>,
        approved: Boolean = true,
        next: List<List<Item>> = emptyList(),
        nextExtra: ScreenBuilder.() -> Unit = {},
        call: JsonObject = read(),
        extra: ScreenBuilder.() -> Unit = {},
    ): Harness {
        val harness = Harness(tasks(items, extra), listOf(call, call("fail", null, null, null, "reason" to "Read only.")))
        if (approved) harness.screenshots.approvals += APP to ScriptedModel.INFO.providerId
        val pages = ArrayDeque(next)
        harness.screen.on({ action, _ -> action is ScreenAction.Scroll && pages.isNotEmpty() }) { tasks(pages.removeFirst(), nextExtra) }
        harness.ink()
        return harness
    }

    // The eyes draw each text in grey, or as [styles] says for its label.
    private fun Harness.ink(vararg styles: Pair<String, (InkBox) -> InkBox>) {
        val drawn = styles.toMap()
        eyes.draw = { box ->
            val label = screen.current?.elements?.firstOrNull { it.bounds == box }?.text
            val ink = InkBox(InkBox.WHITE, box.width, box.height)
            (drawn[label]?.invoke(ink) ?: ink.text(InkBox.GREY)).pixels
        }
    }

    private val red: (InkBox) -> InkBox = { it.text(InkBox.RED) }
    private val struck: (InkBox) -> InkBox = { it.text(InkBox.GREY).strike(InkBox.GREY) }

    private fun read(vararg extra: Pair<String, Any>): JsonObject = call(
        "repeat", null, null, null,
        "list" to mapOf("label" to "Tasks"), "effect" to "read", "reason" to "read all", "category" to "reading", "formatting" to true, *extra,
    )

    // The pages of a read's result, and the newest observation after it.
    private fun pages(result: String): String = result.substringAfter("Result (step").let { it.substring(it.indexOf("\nPage 1 of ").takeIf { at -> at >= 0 } ?: it.length) }.substringBefore("\nObservation ")

    private fun current(result: String): String = result.substringAfterLast("\nObservation ")

    private fun tasks(items: List<Item>, extra: ScreenBuilder.() -> Unit = {}): ScreenSnapshot = ScreenBuilder.screen(APP, "Tasks") {
        val list = list("Tasks", 200, 2200, viewId = "tasks")
        items.forEachIndexed { index, item ->
            val top = 200 + index * 200
            val row = if (item.texts.size > 1) namedRow(item.texts, top, list, listRow = item.position) else group("task", top, top + 200, list, listRow = item.position)
            if (item.texts.size == 1) text(item.texts.single(), top + 10, parent = row)
            if (item.texts.isEmpty()) checkbox(false, top + 10, row)
        }
        extra()
    }

    private companion object {
        const val APP = "com.example.tasks"
        const val QUESTION = "Which tasks need attention?"
        const val PARTLY_READ = "Formatting (red text, strikethrough) was read on 1 of 1 screens of this read, but 1 row stayed unchecked: a text " +
            "without a mark showed none, and one marked \"formatting not checked\" says nothing. Only another list read (repeat with effect " +
            "read) that shows those rows can check them; scrolling or looking at the screen cannot."

        // The box of the second row's text.
        val FORBIDDEN = IntRect(40, 410, 1040, 530)
    }
}
