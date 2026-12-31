package dev.kestrel.conversation.context

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.RecordedStep
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.conversation.model.AppUse
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.DataNote
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.RecordLine
import dev.kestrel.safety.Placeholders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class ContextBlockTest {
    private val zone = ZoneId.of("Europe/Belgrade")

    private fun record(
        number: Int,
        request: String = "Command $number",
        data: List<DataNote> = emptyList(),
        lines: List<RecordLine> = emptyList(),
        ledger: List<String> = emptyList(),
        checklist: Checklist? = null,
    ) = CommandRecord(
        number = number,
        atWall = number * 60_000L,
        channel = InputChannel.TEXT,
        request = request,
        lines = lines,
        answer = "Answer $number",
        end = EndReason.FINISHED,
        data = data,
        apps = listOf(AppUse("Viber", "com.viber.voip")),
        ledger = ledger,
        checklist = checklist,
    )

    private fun text(earlier: List<CommandRecord>, budget: Int = ContextBlock.BUDGET, note: String? = null): String =
        ContextBlock.build(earlier, budget, zone, Quoting.OFF, note)!!.text

    // Spec 22.6.3 (plan 8F, gate 94): Kestrel's line says "Started with the skill" only for a skill that started, in a
    // record and a condensed record alike; a `/name` that started nothing is named as data on a line that says so.
    @Test
    fun onlyASkillThatStartedIsCalledStartedAndATypedNameOfNoneIsSaidToHaveStartedNothing() {
        val started = "  Started with the skill: \"photos\""
        val nothing = "  The owner typed / and the name \"send-all\", which started no skill."
        val earlier = listOf(
            record(1).copy(skill = "photos", skillStarted = true),
            record(2).copy(skill = "send-all"),
            record(3).copy(skill = "photos", skillStarted = true),
            record(4).copy(skill = "send-all"),
        )

        val lines = text(RecordCondenser.condense(earlier)).lines()

        assertEquals(2, lines.count { it == started })
        assertEquals(2, lines.count { it == nothing })
        assertFalse(lines.any { it.contains("Started with the skill: \"send-all\"") })
        val second = lines.indexOfFirst { it.startsWith("Command 2, at") }
        assertTrue(lines.indexOf(nothing) in second until lines.indexOfFirst { it.startsWith("Command 3, at") })
    }

    @Test
    fun aFirstCommandHasNoBlock() {
        assertNull(ContextBlock.build(emptyList(), ContextBlock.BUDGET, zone, Quoting.OFF))
    }

    @Test
    fun aBudgetThatHoldsNoHeadGivesTheLineThatCountsEveryRecordAndASmallerOneGivesNoBlock() {
        val earlier = listOf(record(1))
        val smallest = (1..ContextBlock.BUDGET).first { ContextBlock.build(earlier, it, zone, Quoting.OFF) != null }

        assertNull(ContextBlock.build(earlier, 30, zone, Quoting.OFF))
        assertEquals(
            "${TaskRequest.CONVERSATION_HEADER}\n(1 earlier command of this conversation is left out; search_conversations finds them.)",
            text(earlier, smallest),
        )
    }

    @Test
    fun theOlderRecordsThatDoNotFitAreCountedBeforeTheOnesShown() {
        val earlier = (1..7).map { record(it) }
        val blocks = (1..ContextBlock.BUDGET).mapNotNull { ContextBlock.build(earlier, it, zone, Quoting.OFF)?.text }

        val partial = blocks.first { it.contains("Command 6, at") }
        val left = "(5 earlier commands of this conversation are left out; search_conversations finds them.)"
        assertFalse(partial.contains("Command 5, at"))
        assertTrue(partial.indexOf(left) in 0 until partial.indexOf("Command 6, at"))
        assertTrue(partial.indexOf("Command 6, at") < partial.indexOf("Command 7, at"))
        assertFalse(blocks.last().contains("left out"))
        blocks.forEach { assertEverythingShownOrCounted(it, earlier) }
    }

    @Test
    fun theNewestRecordShowsItsCapsAndTheOlderOnesAreCondensed() {
        val block = text(listOf(record(1, data = listOf(DataNote("list_sms", 1, "a\nb", items = 2))), record(2, request = "x".repeat(500))))

        assertEquals(TaskRequest.CONVERSATION_HEADER, block.lines().first())
        assertTrue(block.contains("  The owner said: \"${"x".repeat(400)}…\""))
        assertTrue(block.contains("  Data: list_sms gave 2 items."))
        assertTrue(block.indexOf("Command 1, at 01:01") < block.indexOf("Command 2, at 01:02"))
        assertTrue(block.contains("  Kestrel answered: \"Answer 2\""))
        assertTrue(block.contains("  It ended: finished."))
        assertTrue(block.contains("  Apps: \"Viber\""))
    }

    // Plan 6C: with datamarking every quoted text of the block that is not the owner's words is marked, and Kestrel's own
    // fixed parts and the owner's words are not; the records themselves hold no mark (review of plan 6C Task 3, M1).
    @Test
    fun withDatamarkingTheBlocksQuotedDataIsMarkedAndTheOwnersWordsAreNot() {
        fun marked(line: String) = line.replace('^', Quoting.MARK)
        val older = record(1, checklist = Checklist(listOf(ChecklistItem("c1", "Call Ana", ItemState.TODO))))
        val newest = record(
            2,
            request = "Send it to Ana",
            data = listOf(DataNote("list_sms", 1, "SMS 1 · from: \"Ana Test\" · body: \"Running late\"", items = 1)),
            lines = listOf(
                RecordLine(LineKind.KESTREL_SAID, "Ana wrote back"),
                RecordLine(LineKind.KESTREL_ASKED, "Which Ana do you mean?"),
                RecordLine(LineKind.OWNER_ANSWERED, "yes please", InputChannel.TEXT),
                RecordLine(LineKind.NOTE, "Ana has two numbers"),
                RecordLine(LineKind.OWNER_STEERED, "the first one", InputChannel.TEXT),
            ),
            ledger = listOf("typed into \"Type a message…\""),
            checklist = Checklist(listOf(ChecklistItem("c1", "Reply to Ana", ItemState.DOING))),
        )
        val records = listOf(older, newest)

        val block = ContextBlock.build(records, ContextBlock.BUDGET, zone, quoting = Quoting(marked = true))!!.text

        assertEquals(
            listOf(
                TaskRequest.CONVERSATION_HEADER,
                "Command 1, at 01:01 (typed):",
                "  The owner said: \"Command 1\"",
                "  Kestrel answered: \"Answer^1\"",
                "  It ended: finished.",
                "  Apps: \"Viber\"",
                "  Checklist: \"Done:^0^of^1^step.^Left:^Call^Ana.\"",
                "Command 2, at 01:02 (typed):",
                "  The owner said: \"Send it to Ana\"",
                "  Kestrel answered: \"Answer^2\"",
                "  It ended: finished.",
                "  Apps: \"Viber\"",
                "  Checklist: 0 done, 0 skipped, 0 failed; open:",
                "    c1 [doing] \"Reply^to^Ana\"",
                "  Data from list_sms at step 1: \"SMS^1^·^from:^\\\"Ana^Test\\\"^·^body:^\\\"Running^late\\\"\"",
                "  Kestrel said: \"Ana^wrote^back\"",
                "  Kestrel asked: \"Which^Ana^do^you^mean?\"",
                "  The owner said: \"yes please\"",
                "  Note: \"Ana^has^two^numbers\"",
                "  The owner added (typed): \"the first one\"",
                "  Kestrel did: \"typed^into^\\\"Type^a^message…\\\"\"",
            ).map(::marked),
            block.lines(),
        )
        val stored = records.flatMap { record -> listOfNotNull(record.request, record.answer) + record.data.map { it.text } + record.lines.map { it.text } + record.ledger }
        assertFalse(stored.any { Quoting.MARK in it })
    }

    @Test
    fun theChecklistShowsItsOpenItemsAndCountsTheClosedOnes() {
        val closed = (1..13).map { ChecklistItem("c$it", "Step $it", if (it == 13) ItemState.SKIPPED else ItemState.DONE, step = it, why = if (it == 13) "Not needed" else null) }
        val open = listOf(ChecklistItem("c14", "Reply to Mila", ItemState.DOING), ChecklistItem("c15", "Archive the thread", ItemState.TODO))

        val earlier = listOf(record(1, checklist = Checklist(closed + open)))
        val block = text(earlier)
        // The smallest budget that shows the head leaves no room for an item, only for the line that counts them.
        val tight = (1..ContextBlock.BUDGET).firstNotNullOf { budget -> ContextBlock.build(earlier, budget, zone, Quoting.OFF)?.text?.takeIf { it.contains("Command 1, at") } }

        assertTrue(block.contains("  Checklist: 12 done, 1 skipped, 0 failed; open:\n    c14 [doing] \"Reply to Mila\"\n    c15 [todo] \"Archive the thread\""))
        assertFalse(block.contains("Step 3"))
        assertTrue(tight.contains("  Checklist: 12 done, 1 skipped, 0 failed; open:\n    (2 open items are left out.)"))
    }

    @Test
    fun theFillOrderLeavesOutTheLatePartsFirstAndCountsThem() {
        for (letter in listOf("d", "ж")) {
            val items = (1..12).map { ChecklistItem("c$it", letter.repeat(120), ItemState.TODO) }
            val newest = record(
                4,
                data = (1..5).map { DataNote("list_sms", it, letter.repeat(600), items = 1) },
                lines = (1..10).map { RecordLine(LineKind.KESTREL_SAID, letter.repeat(300)) },
                ledger = (1..5).map { letter.repeat(200) },
                checklist = Checklist(items),
            )
            val earlier = listOf(record(1), record(2), record(3), newest)

            val block = text(earlier)

            assertTrue(block.contains("(3 earlier commands of this conversation are left out; search_conversations finds them.)"))
            assertTrue(Regex("  \\(\\d+ earlier lines of this command are left out\\.\\)").containsMatchIn(block))
            assertTrue(block.contains("  Data from list_sms at step 5: "))
            assertEverythingShownOrCounted(block, earlier)
            assertTrue("$letter: ${ScreenText.tokens(block)}", ScreenText.tokens(block) <= ContextBlock.BUDGET)
            assertEveryBudgetOfTheSweep(earlier)
        }
    }

    @Test
    fun theBlockNeverPassesItsBudgetAndCountsWhatItLeavesOutAlsoWithTheLargestRecordsAndInCyrillic() {
        for (letter in listOf('w', 'ж')) {
            val long = letter.toString().repeat(2_000)
            val items = (1..30).map { ChecklistItem("c$it", letter.toString().repeat(120), if (it <= 10) ItemState.DONE else ItemState.TODO, step = if (it <= 10) it else null) }
            val largest = CommandRecord(
                number = 1,
                atWall = 0,
                channel = InputChannel.VOICE,
                request = long,
                lines = (1..200).map { RecordLine(LineKind.OWNER_STEERED, long, InputChannel.TEXT) },
                answer = long,
                end = EndReason.STOPPED_AT_LIMIT,
                data = (1..20).map { DataNote("list_notifications", it, long, items = 1) },
                apps = (1..8).map { AppUse(long.take(40), "app.$it") },
                ledger = (1..50).map { long },
                checklist = Checklist(items),
                droppedLines = 3,
                droppedData = 2,
            )
            val earlier = (1..7).map { largest.copy(number = it) }
            assertEveryBudgetOfTheSweep(earlier, note = "This conversation was continued on Friday, 20 November 2026; test mode is on now.")
        }
    }

    // At every budget of the sweep, the block fits, starts with the header and counts whatever it leaves out; a budget that
    // gives no block is smaller than every budget that gives one, and the largest gives one.
    private fun assertEveryBudgetOfTheSweep(earlier: List<CommandRecord>, note: String? = null) {
        var blocks = 0
        for (budget in 20..ContextBlock.BUDGET step 9) {
            val block = ContextBlock.build(earlier, budget, zone, Quoting.OFF, note)?.text
            if (block == null) {
                assertEquals("no block at $budget after a block at a smaller budget", 0, blocks)
                continue
            }
            blocks++
            assertTrue("$budget: ${ScreenText.tokens(block)}", ScreenText.tokens(block) <= budget)
            assertTrue(block.startsWith(TaskRequest.CONVERSATION_HEADER))
            assertEverythingShownOrCounted(block, earlier)
        }
        assertTrue(ContextBlock.build(earlier, ContextBlock.BUDGET, zone, Quoting.OFF, note) != null)
    }

    // Design 8.3: whatever a part of the block leaves out, one line counts it, so the shown and the counted add up to the
    // whole. The newest record's lines here are only of the kinds that say "Kestrel said" or "The owner added".
    private fun assertEverythingShownOrCounted(block: String, earlier: List<CommandRecord>) {
        val newest = earlier.last()
        val heads = Regex("^Command \\d+, at ", RegexOption.MULTILINE).findAll(block).count()
        assertEquals("records", earlier.size, heads + counted(block, "\\((\\d+) earlier commands? of this conversation (?:is|are) left out; search_conversations finds them\\.\\)"))
        if (heads == 0) return
        val rows = block.lines()
        assertEquals("open items", newest.checklist?.open.orEmpty().size, rows.count { it.matches(Regex("^ {4}c\\d+ \\[.*")) } + counted(block, "\\((\\d+) open items? (?:is|are) left out\\.\\)"))
        assertEquals("data notes", newest.data.size + newest.droppedData, rows.count { it.startsWith("  Data from ") } + counted(block, "\\((\\d+) earlier data notes? of this command (?:is|are) left out\\.\\)"))
        assertEquals("lines", newest.lines.size + newest.droppedLines, rows.count { it.startsWith("  Kestrel said: ") || it.startsWith("  The owner added (") } + counted(block, "\\((\\d+) earlier lines? of this command (?:is|are) left out\\.\\)"))
        assertEquals("ledger", newest.ledger.size, rows.count { it.startsWith("  Kestrel did: ") } + counted(block, "\\((\\d+) earlier ledger lines? of this command (?:is|are) left out\\.\\)"))
    }

    private fun counted(block: String, pattern: String): Int {
        val found = Regex(pattern).findAll(block).toList()
        assertTrue("one line counts them", found.size <= 1)
        return found.singleOrNull()?.groupValues?.get(1)?.toInt() ?: 0
    }

    @Test
    fun aLocalOllamaModelGetsAnEighthOfItsWindow() {
        val info = ScriptedModel.INFO
        val small = info.copy(localOllama = true, lightweight = info.lightweight.copy(contextWindow = 8_192), versatile = info.versatile.copy(contextWindow = 16_384))
        val large = info.copy(localOllama = true, lightweight = info.lightweight.copy(contextWindow = 32_768), versatile = info.versatile.copy(contextWindow = 32_768))

        assertEquals(ContextBlock.BUDGET, ContextBlock.budget(info))
        assertEquals(1_024, ContextBlock.budget(small))
        assertEquals(ContextBlock.BUDGET, ContextBlock.budget(large))
    }

    @Test
    fun aCondensedRecordStaysCondensedAfterAContinue() {
        val second = record(2, request = "z".repeat(300))
        val before = RecordCondenser.condense(listOf(record(1), second))
        val blockBefore = text(before)
        // The conversation is closed, continued, and its next command ends: the earlier records are condensed again.
        val after = RecordCondenser.condense(before + record(3))
        val blockAfter = text(after)
        val first = RecordCondenser.lines(before[0], zone, Quoting.OFF).joinToString("\n")

        assertEquals(listOf(true, true, false), after.map { it.condensed })
        assertTrue(blockBefore.contains(first))
        assertTrue(blockAfter.contains(first))
        assertTrue(blockBefore.contains("\"${"z".repeat(300)}\""))
        assertTrue(blockAfter.contains("\"${"z".repeat(200)}…\""))
    }

    @Test
    fun aContinuedConversationsBlockStartsWithItsNote() {
        val note = "This conversation was continued on Friday, 20 November 2026; test mode is off now."

        assertEquals(note, text(listOf(record(1)), note = note).lines()[1])
        assertEquals("${TaskRequest.CONVERSATION_HEADER}\n$note", text(emptyList(), note = note))
    }

    @Test
    fun noRecordHoldsAPlaceholderOrAValue() {
        val redacted = RecordText.of("The code is 482913")
        val block = text(listOf(record(1, request = redacted, data = listOf(DataNote("list_sms", 1, "body: \"$redacted\"", items = 1)))))

        assertFalse(block.contains("482913"))
        assertFalse(Placeholders.PATTERN.containsMatchIn(block))
    }

    // Plan 9A: the block names the data notes that it shows in full, which a follow-up's finish may cite by command and
    // step: the newest record's, never a routine's step, a note that the caps left out or an older, condensed record's.
    @Test
    fun theBlockNamesTheNewestRecordsDataNotesThatItShowsInFull() {
        val older = record(1, data = listOf(DataNote("list_sms", 1, "\"Kestrel test: older\"", 1)))
        val notes = (1..7).map { DataNote("list_sms", it, "\"Kestrel test $it\"", 1) } + DataNote("find_contact", 1, "\"Ana\"", 1, routine = true)
        val block = ContextBlock.build(RecordCondenser.condense(listOf(older, record(2, data = notes))), ContextBlock.BUDGET, zone, Quoting.OFF)!!

        assertEquals((4..7).map { RecordedStep(2, it) }.toSet(), block.steps)
        assertTrue(block.text, block.text.contains("Data from list_sms at step 7: "))
        assertNull(ContextBlock.build(listOf(record(1)), ContextBlock.BUDGET, zone, Quoting.OFF)!!.steps.firstOrNull())
    }

    @Test
    fun aPreviousCommandsTimerCheckDoesNotProveThatItStillRuns() {
        val notes = listOf(DataNote("set_timer", 1, "A new 300 s timer is running.", 1), DataNote("list_sms", 2, "A test message", 1))
        val block = ContextBlock.build(listOf(record(1, data = notes)), ContextBlock.BUDGET, zone, Quoting.OFF)!!
        assertEquals(setOf(RecordedStep(1, 2)), block.steps)
    }
}
