package dev.kestrel.agent

import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.loop.ListLoop
import dev.kestrel.agent.loop.Redacted
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.Capture
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, Task 15: `repeat` in a run, its safety, its steps and its record. */
class RepeatTest {
    private companion object {
        const val SECOND_TAP_READ = 4
    }

    @Test
    fun readingAListPreservesTheColourAndStrikethroughThatItsTreeOmits() = runTest {
        val screen = ScreenBuilder.screen("com.example.notes", "Notes") {
            val list = list("Notes", 200, 2200, viewId = "notes")
            namedRow(listOf("Past"), 300, parent = list)
            namedRow(listOf("Closed"), 500, parent = list)
            namedRow(listOf("Plain"), 700, parent = list)
            namedRow(listOf("Covered"), 900, parent = list)
            namedRow(listOf("Obscured"), 1100, parent = list)
            button("Floating", 1100)
        }
        for (approved in listOf(false, true)) {
            val harness = Harness(
                screen,
                listOf(
                    call("repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "read", "reason" to "read all", "category" to "reading", "formatting" to true),
                    call("fail", null, null, null, "reason" to "Read only."),
                ),
            )
            if (approved) harness.screenshots.approvals += "com.example.notes" to ScriptedModel.INFO.providerId
            val image = object : Capture.Image {
                override val width = 1080
                override val height = 2200

                override fun pixels(box: IntRect): IntArray = IntArray(box.width * box.height) { i ->
                    val x = i % box.width
                    val y = i / box.width
                    val stroke = x in 12..180 && y in 8..32 && (x % 12 < 3 || (box.top == 410 && y == 20))
                    when {
                        !stroke -> 0xFFFFFFFF.toInt()
                        box.top == 210 || box.top >= 800 -> 0xFFE04830.toInt()
                        else -> 0xFF666666.toInt()
                    }
                }

                override fun close() = Unit
            }
            harness.eyes.capture = Capture.Captured(image, 0, 100, listOf(IntRect(0, 100, 1080, 2300)), listOf(IntRect(0, 900, 1080, 960)))
            harness.run("Which notes need attention?")
            val lines = harness.requestText(1).lines()
            assertEquals(approved, lines.any { "\"Past\"" in it && "red text" in it })
            assertEquals(approved, lines.any { "\"Closed\"" in it && "strikethrough" in it })
            assertTrue(lines.none { ("\"Plain\"" in it || "\"Covered\"" in it || "\"Obscured\"" in it) && ("red text" in it || "strikethrough" in it) })
            assertEquals(if (approved) 1 else 0, harness.eyes.captures)
            assertTrue(harness.eyes.encoded.isEmpty())
        }
    }

    @Test
    fun aFailedScrollDoesNotProveThatTheScanReachedItsEnd() = runTest {
        val harness = harness(
            listOf("First", "Second"),
            call(
                "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "read",
                "reason" to "read every page", "category" to "reading",
            ),
            call("fail", null, null, null, "reason" to "Only inspected."),
        )
        harness.screen.outcome = { dev.kestrel.agent.port.ActionOutcome(done = false, method = "failed") }
        harness.run("Which notes are duplicates?")
        val result = harness.requestText(1)
        assertTrue(result, "list's end was not reached" in result)
    }

    @Test
    fun readingAListReturnsTheIntermediatePagesWithoutTappingRows() = runTest {
        val harness = harness(
            listOf("First", "Second"),
            call(
                "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "read",
                "reason" to "find duplicates", "category" to "reading",
            ),
            call("fail", null, null, null, "reason" to "Only inspected."),
        )
        val pages = ArrayDeque(listOf(listOf("Second", "Middle"), listOf("Middle", "Last")))
        harness.screen.on({ action, _ -> action is ScreenAction.Scroll && pages.isNotEmpty() }) { notes(pages.removeFirst()) }
        harness.run("Which notes are duplicates?")

        assertEquals(3, harness.screen.actions.size)
        assertTrue(harness.screen.actions.all { it is ScreenAction.Scroll })
        val result = harness.requestText(1)
        assertTrue(result, "Middle" in result && "Last" in result && "list's end was reached" in result)
        // A77: the read leaves the list at its end and says that one far scroll brings back its top.
        assertTrue(result, "To go back to the list's top, scroll up with far." in result)
    }

    // Plan 9B, A85: TasksDueNextWeek in androidworld-run-20261224-221626 read the task list's scrolling container, which offered
    // only to scroll back up while the list inside it went on; the read said that the list's end was reached after the first
    // rows, and the count was wrong. A read of such a container reads the list inside it.
    @Test
    fun aReadOfAContainerReadsTheListInsideIt() = runTest {
        fun tasks(titles: List<String>) = ScreenBuilder.screen("com.example.tasks", "Tasks") {
            val outer = container("Task list", 200, 2200, viewId = "coordinator")
            val list = innerList(200, 2200, parent = outer, viewId = "recycler")
            titles.forEachIndexed { index, title -> text(title, 210 + index * 200, parent = list) }
        }
        val read = call(
            "repeat", null, null, null, "list" to mapOf("label" to "Task list"), "effect" to "read",
            "reason" to "count the tasks", "category" to "reading",
        )
        val harness = Harness(tasks(listOf("Monday", "Tuesday")), listOf(read, call("fail", null, null, null, "reason" to "Only counted.")))
        val pages = ArrayDeque(listOf(listOf("Tuesday", "Wednesday"), listOf("Wednesday", "Thursday")))
        harness.screen.on({ action, _ -> action is ScreenAction.Scroll && pages.isNotEmpty() }) { tasks(pages.removeFirst()) }

        harness.run("How many tasks are due next week?")

        val result = harness.requestText(1)
        assertTrue(result, "Thursday" in result && "list's end was reached" in result)
    }

    @Test
    fun theListItselfOffersTheReadOperationBeforeTheFirstScroll() = runTest {
        val harness = harness(listOf("First", "Second"), call("fail", null, null, null, "reason" to "Stopped."))
        harness.run("Which notes are duplicates?")
        val prompt = harness.requestText(0)
        assertTrue(prompt, prompt.lineSequence().any { "Notes" in it && "repeat" in it && "read" in it })
    }

    // Fix round 4: each of a loop's actions is one step, and its first action is the step of the call that asked for it,
    // as a tap is, so a read of three pages costs three steps, not four.
    @Test
    fun aLoopsFirstActionIsTheStepOfItsOwnCall() = runTest {
        val harness = harness(
            listOf("First", "Second"),
            call(
                "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "read",
                "reason" to "read every page", "category" to "reading",
            ),
            call("fail", null, null, null, "reason" to "Only inspected."),
        )
        val pages = ArrayDeque(listOf(listOf("Second", "Middle"), listOf("Middle", "Last")))
        harness.screen.on({ action, _ -> action is ScreenAction.Scroll && pages.isNotEmpty() }) { notes(pages.removeFirst()) }

        val report = harness.run("Which notes are duplicates?")

        assertEquals(3, harness.screen.actions.size)
        val result = harness.requestText(1)
        assertTrue(result, "Result (step 3): repeat read 3 pages" in result)
        assertEquals(4, report.steps)
    }

    // Fix round 4: what a read read is evidence, as a data tool's result is: finish may cite its step, and the audit reads
    // its pages, so a question answered from a long list can finish.
    @Test
    fun aReadsStepIsEvidenceForFinishAndTheAuditReadsItsPages() = runTest {
        val harness = harness(
            listOf("First", "Second"),
            call("update_checklist", null, null, null, "items" to listOf(mapOf("text" to "Read", "state" to "todo"))),
            call(
                "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "read",
                "reason" to "count the notes", "category" to "reading", "completes" to listOf("c1"),
            ),
            call("finish", null, null, null, "summary" to "4", "evidence" to listOf(mapOf("step" to 4))),
            call("fail", null, null, null, "reason" to "Stopped"),
        )
        val pages = ArrayDeque(listOf(listOf("Second", "Middle"), listOf("Middle", "Last")))
        harness.screen.on({ action, _ -> action is ScreenAction.Scroll && pages.isNotEmpty() }) { notes(pages.removeFirst()) }

        val report = harness.run("How many notes do I have?")

        assertEquals(4, report.checklist?.items?.single()?.step)
        assertEquals(harness.model.requests.drop(2).joinToString { it.messages.last().toString() }, EndReason.FINISHED, report.end)
        val text = harness.model.audits.single().messages.filterIsInstance<dev.kestrel.providers.chat.ChatMessage.User>()
            .flatMap { it.parts }.filterIsInstance<dev.kestrel.providers.chat.Part.Text>().joinToString { it.text }
        assertTrue(text, "First" in text && "Middle" in text && "Last" in text)
    }

    // Fix round 4: open-and-return brings back what each opened row showed, so the details of many records come back in
    // one call, and its step is evidence as a read's is.
    @Test
    fun openAndReturnBringsBackWhatEachOpenedRowShowed() = runTest {
        val titles = listOf("Pasta", "Soup")
        fun recipes() = ScreenBuilder.screen("com.example.recipes", "Recipes") {
            val list = list("Recipes", 200, 2200, viewId = "recipes", atTop = true)
            titles.forEachIndexed { index, title -> namedRow(listOf(title), 200 + index * 200, parent = list) }
        }
        val harness = Harness(
            recipes(),
            listOf(
                call(
                    "repeat", null, null, null, "list" to mapOf("label" to "Recipes"), "effect" to "open-and-return",
                    "reason" to "read each recipe", "category" to "reading",
                ),
                call("finish", null, null, null, "summary" to "Soup", "evidence" to listOf(mapOf("step" to 5))),
            ),
        )
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label in titles }) { snapshot ->
            val title = snapshot.element((harness.screen.actions.last() as ScreenAction.Tap).key)!!.label!!
            ScreenBuilder.screen("com.example.recipes", title) { text("Directions for $title: add black garlic", 400) }
        }
        harness.screen.on({ action, _ -> action is ScreenAction.Global }) { recipes() }

        val report = harness.run("Which recipe uses black garlic?")

        val result = harness.requestText(1)
        assertTrue(result, "Directions for Pasta" in result && "Directions for Soup" in result)
        assertEquals(EndReason.FINISHED, report.end)
    }

    // A76: an opened row's screen whose own list has the class of the loop's list, in another window with the same key or in
    // the same window with another view ID, is not the loop's list: the loop goes back and opens the next row. Before, it took
    // that list for its own and stopped, because the change could not be attributed to one item.
    @Test
    fun aListOnTheOpenedRowsScreenIsNotTheLoopsList() = runTest {
        for (sameWindow in listOf(false, true)) {
            val result = openAndReturn(listOf("Road Riding", "City Stroll")) { title ->
                ScreenBuilder("com.example.tracks", title, windowId = if (sameWindow) 1 else 2).apply {
                    text("Distance of $title", 300)
                    list("Tracks", 200, 2200, viewId = if (sameWindow) "intervals" else "tracks")
                }.build()
            }
            assertTrue(result, "repeat did 2 rows" in result && "Distance of Road Riding" in result && "Distance of City Stroll" in result)
        }
    }

    // A76: two equal rows that an opening leaves unchanged are told apart by their places in the list, so both are opened;
    // when the list comes back with its rows moved, the places no longer hold, and the loop stops at the second equal row.
    @Test
    fun equalRowsAreOpenedByTheirPlacesWhileTheListComesBackAsItWas() = runTest {
        val detail: (String) -> ScreenSnapshot = { title -> ScreenBuilder("com.example.tracks", title, windowId = 2).apply { text("Directions of $title", 300) }.build() }
        val same = openAndReturn(listOf("Avocado Toast", "Avocado Toast", "Bread"), detail = detail)
        assertTrue(same, "repeat did 3 rows" in same && "the list's end was reached" in same)

        val moved = openAndReturn(listOf("Avocado Toast", "Avocado Toast", "Bread"), shift = 10, detail = detail)
        assertTrue(moved, "repeat did 1 rows" in moved && ListLoop.UNPLACED in moved)
    }

    // A77: a call from the rows that show, right after a repeat on the same list with the same effect and rows unchanged, goes
    // on after the rows that that repeat did; it does not open them again. After another step between them, or with the rows
    // moved, nothing proves what the first repeat did, and the call begins at the first matching row that shows.
    @Test
    fun aLoopFromTheRowsThatShowGoesOnAfterTheRowsThatTheLoopBeforeItDid() = runTest {
        val (opened, second) = twoOpenings()
        assertEquals(listOf("Pasta", "Soup"), opened)
        assertTrue(second, "it went on after the rows that the repeat before it did" in second && "Directions for Soup" in second)

        val between = twoOpenings(between = call("update_checklist", null, null, null, "items" to listOf(mapOf("text" to "Read the recipes", "state" to "doing"))))
        assertEquals(listOf("Pasta", "Pasta"), between.first)
        assertTrue(between.second, "it began at the rows that show, with no rows done before" in between.second)

        assertEquals(listOf("Pasta", "Pasta"), twoOpenings(moved = true).first)
    }

    // A78: the rows that show prove what the loop before knew only in the same screen context, at the same positions and in the
    // same state. A switch to another tab with the same list view and rows, rows that the list now gives other positions in
    // the same places, and a checkbox that changed each make the second call begin again.
    @Test
    fun aLoopBeginsAgainAfterAChangeOfTabPositionsOrState() = runTest {
        for (change in Change.entries) {
            val (opened, second) = twoOpenings(change = change)
            assertEquals(change.name, listOf("Pasta", "Pasta"), opened)
            assertTrue(second, "it began at the rows that show, with no rows done before" in second)
        }
    }

    // What changes on the screen of [twoOpenings] once its second call was made, while every row keeps its bounds and texts.
    private enum class Change { TAB, POSITIONS, CHECKBOX }

    // The titles that two open-and-return calls of one row each opened, the first from the top and the second from the rows
    // that show, with [between] as a step between them; with [moved], the app moves its rows 10 pixels lower by itself once the
    // second call was made, and with [change], it changes that on its screen instead. The second value is the second call's
    // result.
    private suspend fun twoOpenings(between: kotlinx.serialization.json.JsonObject? = null, moved: Boolean = false, change: Change? = null): Pair<List<String>, String> {
        val titles = listOf("Pasta", "Soup", "Stew")
        var lowered = 0
        var changed = false
        fun recipes() = ScreenBuilder.screen("com.example.recipes", "Recipes") {
            tab("Lunch", 80, selected = !(changed && change == Change.TAB))
            tab("Dinner", 80, selected = changed && change == Change.TAB, left = 540, right = 1040)
            val list = list("Recipes", 200, 2200, viewId = "recipes", atTop = true)
            titles.forEachIndexed { index, title ->
                val top = 200 + lowered + index * 200
                val row = namedRow(listOf(title), top, parent = list, listRow = index + if (changed && change == Change.POSITIONS) 3 else 0)
                checkbox(changed && change == Change.CHECKBOX && index == 1, top + 60, parent = row)
            }
        }
        fun open(vararg from: Pair<String, Any>) = call(
            "repeat", null, null, null, "list" to mapOf("label" to "Recipes"), "effect" to "open-and-return", "count" to 1,
            "reason" to "read each recipe", "category" to "reading", *from,
        )
        val replies = listOfNotNull(open(), between, open("from" to "here"), call("fail", null, null, null, "reason" to "Only inspected."))
        val harness = Harness(recipes(), replies)
        val opened = mutableListOf<String>()
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label in titles }) { snapshot ->
            val title = snapshot.element((harness.screen.actions.last() as ScreenAction.Tap).key)!!.label!!
            opened += title
            ScreenBuilder("com.example.recipes", title, windowId = 2).apply { text("Directions for $title", 300) }.build()
        }
        harness.screen.on({ action, _ -> action is ScreenAction.Global }) { recipes() }
        harness.screen.onSnapshot = {
            if (moved && lowered == 0 && harness.model.left <= 1) {
                lowered = 10
                harness.screen.current = recipes()
            }
            if (change != null && !changed && harness.model.left <= 1) {
                changed = true
                harness.screen.current = recipes()
            }
        }
        harness.run("Which recipe uses black garlic?")
        return opened to harness.requestText(if (between == null) 2 else 3)
    }

    // The result of one open-and-return over a list of [titles], whose rows open [detail]; Back shows the list again, its rows
    // [shift] pixels lower each time.
    private suspend fun openAndReturn(titles: List<String>, shift: Int = 0, detail: (String) -> ScreenSnapshot): String {
        var lowered = 0
        fun tracks() = ScreenBuilder.screen("com.example.tracks", "Tracks") {
            val list = list("Tracks", 200, 2200, viewId = "tracks", atTop = true)
            titles.forEachIndexed { index, title -> namedRow(listOf(title), 200 + lowered + index * 200, parent = list) }
        }
        val harness = Harness(
            tracks(),
            listOf(
                call(
                    "repeat", null, null, null, "list" to mapOf("label" to "Tracks"), "effect" to "open-and-return",
                    "reason" to "read each track", "category" to "reading",
                ),
                call("fail", null, null, null, "reason" to "Only inspected."),
            ),
        )
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label in titles }) { snapshot ->
            detail(snapshot.element((harness.screen.actions.last() as ScreenAction.Tap).key)!!.label!!)
        }
        harness.screen.on({ action, _ -> action is ScreenAction.Global }) {
            lowered += shift
            tracks()
        }
        harness.run("Which track is the longest?")
        return harness.requestText(1)
    }

    // A76: a loop that acts on rows begins at the list's top, so after a read left the list at its end, the matching rows
    // above it are handled too, and the result says that it scrolled up first.
    @Test
    fun aLoopThatActsOnRowsBeginsAtTheListsTop() = runTest {
        var shown = listOf("keep 3", "old 4")
        var top = false
        val harness = Harness(notes(shown, atTop = false), listOf(repeatDelete, call("fail", null, null, null, "reason" to "Stopped")))
        harness.owner.confirms += ConfirmEnd.YES
        harness.screen.on({ action, _ -> (action as? ScreenAction.Scroll)?.direction == Direction.UP && !top }) {
            top = true
            shown = listOf("old 1", "keep 2") + shown
            notes(shown, atTop = true)
        }
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label == "Delete" }) { snapshot ->
            val tap = harness.screen.actions.last() as ScreenAction.Tap
            val row = snapshot.element(tap.key)!!.let { delete -> snapshot.elements.first { it.key == delete.key }.parent!! }
            shown = shown - snapshot.elements.first { it.parent == row && it.label != "Delete" }.label!!
            notes(shown, atTop = top)
        }

        harness.run("Delete my old notes")

        val result = harness.requestText(1)
        assertTrue(result, "repeat did 2 rows" in result && "it first scrolled up 1 time to the list's top" in result)
        assertEquals(listOf("keep 2", "keep 3"), shown)
        // A77: the way back to the top reads no page, so it is a fling, which moves a list many pages in one action.
        val scrolls = harness.screen.actions.filterIsInstance<ScreenAction.Scroll>()
        assertEquals(listOf(true), scrolls.filter { it.direction == Direction.UP }.map { it.fling })
        assertTrue(scrolls.filter { it.direction == Direction.DOWN }.none { it.fling })
    }

    // A79, finding 4: a row's Delete button is found by its place, which another row takes when the list reorders between the
    // loop's choice of a row and its tap. The tap needs the button to belong to the chosen row, which must still match, so
    // the row that moved there is never deleted.
    @Test
    fun aListThatReordersBeforeTheTapNeverDeletesTheRowThatMovedThere() = runTest {
        val shown = mutableListOf("old 1", "keep", "old 2")
        val harness = Harness(notes(shown), listOf(repeatDelete, call("fail", null, null, null, "reason" to "Stopped")))
        harness.owner.confirms += ConfirmEnd.YES
        val deleted = deletions(harness, shown) { notes(it) }
        beforeSecondTap(harness, deleted) {
            shown.reverse()
            notes(shown)
        }

        harness.run("Delete my old notes")

        assertEquals(listOf("old 1"), deleted)
        assertEquals(1, harness.screen.actions.count { it is ScreenAction.Tap })
    }

    // A79, finding 5: a delete of the loop acts on one matching row only. A delete that the screen's selection makes a bulk
    // delete is refused before it runs, whether the selection was there from the start or came after a single row's yes.
    @Test
    fun aLoopNeverRunsABulkDelete() = runTest {
        val shown = mutableListOf("old 1", "keep", "old 2")
        val selected = Harness(notes(shown, checked = setOf("keep", "old 2")), listOf(repeatDelete, call("fail", null, null, null, "reason" to "Stopped")))
        selected.owner.confirms += ConfirmEnd.YES
        deletions(selected, shown) { notes(it, checked = setOf("keep", "old 2")) }

        selected.run("Delete my old notes")

        assertEquals(0, selected.screen.actions.count { it is ScreenAction.Tap })
        assertEquals(0, selected.owner.confirmations.size)
        val result = selected.requestText(1)
        assertTrue(result, "repeat did 0 rows" in result && "it stopped: refused" in result)

        val later = mutableListOf("old 1", "keep", "old 2", "old 3")
        val covered = Harness(notes(later), listOf(repeatDelete, call("fail", null, null, null, "reason" to "Stopped")))
        covered.owner.confirms += ConfirmEnd.YES
        var selecting = false
        val deleted = deletions(covered, later) { notes(it, checked = if (selecting) setOf("keep", "old 3") else emptySet()) }
        beforeSecondTap(covered, deleted) {
            selecting = true
            notes(later, checked = setOf("keep", "old 3"))
        }

        covered.run("Delete my old notes")

        assertEquals(listOf("old 1"), deleted)
        assertEquals(1, covered.screen.actions.count { it is ScreenAction.Tap })
        assertEquals(1, covered.owner.confirmations.size)
    }

    // A79, review 2: rows that become checked after the yes and before the press make the row's Delete a bulk delete. The
    // press checks the delete's scope again on the screen that it presses on, so it never runs.
    @Test
    fun rowsCheckedBetweenTheYesAndThePressStopThePress() = runTest {
        val shown = mutableListOf("old 1", "keep", "old 2")
        val deleting = call(
            "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "remove", "control" to "Delete", "match" to "old",
            "reason" to "Deleting the old notes", "category" to "deleting",
        )
        val harness = Harness(notes(shown, boxes = true), listOf(deleting, call("fail", null, null, null, "reason" to "Stopped")))
        harness.owner.confirms += ConfirmEnd.YES
        val deleted = deletions(harness, shown) { notes(it, boxes = true) }
        var presses = 0
        harness.screen.outcome = { action ->
            val guard = (action as? ScreenAction.Tap)?.guard
            if (guard == null) {
                ActionOutcome(done = true, method = "fake")
            } else {
                // The app checks two rows while the press is on its way; the port presses only on a screen that the guard accepts.
                val pressed = notes(shown, checked = setOf("keep", "old 2"), boxes = true)
                harness.screen.current = pressed
                if (guard(pressed)) ActionOutcome(done = true, method = "fake").also { presses++ } else ActionOutcome(done = false, reason = "changed")
            }
        }

        harness.run("Delete my old notes")

        assertEquals(1, harness.owner.confirmations.size)
        assertEquals(0, presses)
        assertEquals(emptyList<String>(), deleted)
        // Spec 8.9: Kestrel never says that it does what the press's last check stopped.
        assertEquals(emptyList<String>(), harness.goal.doings)
    }

    // A tap on a row's Delete removes that row from [shown] and shows [screen] of the rest; the titles that it removed, in order.
    private fun deletions(harness: Harness, shown: MutableList<String>, screen: (List<String>) -> ScreenSnapshot): List<String> {
        val deleted = mutableListOf<String>()
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label == "Delete" }) { snapshot ->
            val tap = harness.screen.actions.last() as ScreenAction.Tap
            val row = snapshot.element(tap.key)!!.let { delete -> snapshot.elements.first { it.key == delete.key }.parent!! }
            val title = snapshot.elements.first { it.parent == row && it.label != "Delete" && it.text != null }.label!!
            deleted += title
            shown.remove(title)
            screen(shown)
        }
        return deleted
    }

    // The screen becomes [change] on the read that comes after the loop chose its second row and before it taps that row: the
    // fourth read after the first delete (the delete's own screen, the loop's check of it, the loop's choice, the tap's read).
    private fun beforeSecondTap(harness: Harness, deleted: List<String>, change: () -> ScreenSnapshot) {
        var reads = 0
        harness.screen.onSnapshot = {
            if (deleted.size == 1 && ++reads == SECOND_TAP_READ) harness.screen.current = change()
        }
    }

    // A notes app's list of [titles], each row with its title and a "Delete" button, and with [boxes] a box in each row, checked
    // in the rows of [checked].
    private fun notes(titles: List<String>, atTop: Boolean = true, checked: Set<String> = emptySet(), boxes: Boolean = checked.isNotEmpty()): ScreenSnapshot =
        ScreenBuilder.screen("com.example.notes", "Notes") {
            val list = list("Notes", 200, 2200, viewId = "notes", atTop = atTop)
            titles.forEachIndexed { index, title ->
                val row = group("note_$index", 200 + index * 200, 400 + index * 200, parent = list)
                text(title, 210 + index * 200, parent = row)
                if (boxes) checkbox(title in checked, 260 + index * 200, parent = row)
                icon("Delete", 210 + index * 200, parent = row, left = 900, right = 1040)
            }
        }

    private fun harness(titles: List<String>, vararg replies: kotlinx.serialization.json.JsonObject): Harness {
        val shown = titles.toMutableList()
        return Harness(notes(shown), replies.toList()).apply {
            // A tap on a row's Delete removes that row; the list then shows the rest.
            screen.on({ action, snapshot ->
                val key = (action as? ScreenAction.Tap)?.key
                key != null && snapshot.element(key)?.label == "Delete"
            }) { snapshot ->
                val tap = screen.actions.last() as ScreenAction.Tap
                val index = snapshot.elements.indexOfFirst { it.key == tap.key }
                val row = snapshot.elements[index].parent!!
                val title = snapshot.elements.first { it.parent == row && it.label != "Delete" }.label
                shown.remove(title)
                notes(shown)
            }
        }
    }

    private val repeatDelete = call(
        "repeat", null, null, null,
        "list" to mapOf("label" to "Notes"), "effect" to "remove", "control" to "Delete", "match" to "old",
        "reason" to "delete the old notes", "category" to "deleting",
    )

    // Behaviour 4: each delete of the loop passes the safety check, and Standard mode asks once, with a question that says
    // that it repeats; the yes covers the loop's other deletes. Each action is a step of the task.
    @Test
    fun aLoopThatCannotActCannotProveCompletion() = runTest {
        val harness = harness(
            listOf("old"),
            call("update_checklist", null, null, null, "items" to listOf(mapOf("text" to "Remove", "state" to "todo"))),
            call(
                "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "remove", "control" to "Absent",
                "reason" to "remove", "category" to "deleting", "completes" to listOf("c1"),
            ),
            call("fail", null, null, null, "reason" to "Stopped"),
        )
        assertEquals(1, harness.run("Remove").checklist?.open?.size)
        assertTrue(harness.requestText(2).contains("cannot mark c1 done"))
    }

    // A loop that removed a row acted on the screen, whatever stopped it, so the task proves its own result and cannot cite
    // an earlier command's data note; only its checklist completion needs the loop to have finished its work.
    @Test
    fun aLoopThatRemovedARowBeforeItStoppedStillActedForTheFinishsEvidence() = runTest {
        val shown = mutableListOf("old 1", "old 2")
        val harness = Harness(
            notes(shown),
            listOf(
                call(
                    "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "remove", "control" to "Delete", "match" to "old",
                    "reason" to "delete the old notes", "category" to "deleting",
                ),
                call("finish", null, null, null, "summary" to "Deleted.", "evidence" to listOf(mapOf("command" to 1, "step" to 1))),
                call("fail", null, null, null, "reason" to "Stopped"),
            ),
        )
        // Only the first delete removes its row; the next changes nothing that a list without a count can tell from an equal row
        // that moved in, so the loop stops as ambiguous rather than delete again (A77).
        harness.screen.on({ action, snapshot -> shown.size == 2 && (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label == "Delete" }) {
            shown.removeAt(0)
            notes(shown)
        }
        harness.owner.confirms += ConfirmEnd.YES
        val block = "${TaskRequest.CONVERSATION_HEADER}\n  Command 1: \"Which notes are old?\"\n    Data from list_sms at step 1: \"old 1, old 2\""

        val report = harness.run(TaskRequest(Harness.ID, "Delete them", conversation = Redacted.kestrel(block), recordedSteps = setOf(RecordedStep(1, 1)), command = 2))

        val loop = harness.requestText(1)
        assertTrue(loop, "repeat did 1 rows" in loop && "it stopped: ambiguous" in loop)
        val refused = harness.lastRequestText()
        assertTrue(refused, "command 1's data note is no evidence for a task that acted on the screen" in refused)
        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
    }

    @Test
    fun aCorrectionStopsTheNextCoveredDeleteAndKeepsTheFirstInTheResult() = runTest {
        val harness = harness(listOf("old 1", "keep", "old 2"), repeatDelete, call("fail", null, null, null, "reason" to "Stopped"))
        harness.owner.confirms += ConfirmEnd.YES
        harness.screen.beforeAct = { action ->
            if (action is ScreenAction.Tap && harness.screen.actions.any { it is ScreenAction.Tap }) {
                harness.goal.steering += Steer("Keep the rest", SteerChannel.SPOKEN)
            }
        }

        val report = harness.run("Delete my old notes")

        assertEquals(1, harness.screen.actions.count { it is ScreenAction.Tap })
        assertTrue(report.acted)
        assertTrue("repeat did 1 rows" in harness.lastRequestText())
        assertTrue("Keep the rest" in harness.lastRequestText())
    }

    @Test
    fun aLoopsDeletesAreConfirmedOnceInStandardModeAndEachIsAStep() = runTest {
        val harness = harness(
            listOf("old 1", "keep", "old 2", "old 3"),
            repeatDelete,
            call("finish", null, null, null, "summary" to "Deleted the old notes.", "evidence" to listOf(mapOf("target" to mapOf("label" to "keep")))),
        )
        harness.owner.confirms += ConfirmEnd.YES

        val report = harness.run("Delete my old notes")

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(1, harness.owner.confirmations.size)
        assertTrue(
            harness.owner.confirmations.single().question,
            harness.owner.confirmations.single().question.startsWith("This repeats it for every row that contains 'old'. The rows that show now: 'old 1', 'old 2', 'old 3'. Delete 'old 1'"),
        )
        assertEquals(3, harness.screen.actions.count { it is ScreenAction.Tap })
        // The loop's three deletes and its scroll at the list's end are steps, beside the model's two replies.
        assertTrue("steps=${report.steps}", report.steps >= 5)
        val result = harness.requestText(1)
        assertTrue(result, "repeat did 3 rows" in result && "the list's end was reached" in result)
    }

    // The review of plan 9B: a loop's one yes covered rows that the owner was never shown, its question said "every matching
    // row" also without a match, and its match was a folded substring, so "Ana" found "Diana". The question now quotes the
    // match and names the rows that show, and a match is whole words.
    @Test
    fun aLoopsDeleteQuestionQuotesItsMatchAndNamesTheRowsThatHoldItAsWords() = runTest {
        val harness = harness(
            listOf("Ana", "Diana", "Ana list", "keep"),
            call(
                "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "remove", "control" to "Delete", "match" to "Ana",
                "reason" to "delete Ana's notes", "category" to "deleting",
            ),
            call("finish", null, null, null, "summary" to "Deleted.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Diana")))),
        )
        harness.owner.confirms += ConfirmEnd.YES

        harness.run("Delete Ana's notes")

        val question = harness.owner.confirmations.single().question
        assertTrue(question, question.startsWith("This repeats it for every row that contains 'Ana'. The rows that show now: 'Ana', 'Ana list'. Delete 'Ana'"))
        assertEquals(2, harness.screen.actions.count { it is ScreenAction.Tap })
        assertTrue(harness.lastRequestText(), "Diana" in harness.lastRequestText())
    }

    @Test
    fun aLoopWithoutAMatchAsksForEveryRowOfTheList() = runTest {
        val harness = harness(
            listOf("draft 1", "draft 2"),
            call(
                "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "remove", "control" to "Delete",
                "reason" to "delete every note", "category" to "deleting",
            ),
            call("fail", null, null, null, "reason" to "Stop."),
        )
        harness.owner.confirms += ConfirmEnd.YES

        harness.run("Delete all my notes")

        val question = harness.owner.confirmations.single().question
        assertTrue(question, question.startsWith("This repeats it for every row of the list. The rows that show now: 'draft 1', 'draft 2'. Delete 'draft 1'"))
        assertEquals(2, harness.screen.actions.count { it is ScreenAction.Tap })
    }

    // A row that the question did not name, and whose name does not hold the quoted match, is asked about again: here the
    // question names five of seven rows, and each row holds the match only in its second text.
    @Test
    fun aRowWhoseNameTheOwnerWasNotShownIsAskedAboutAgain() = runTest {
        val rows = "ABCDEFG".map { "Note $it" }.toMutableList()
        fun tagged() = ScreenBuilder.screen("com.example.notes", "Notes") {
            val list = list("Notes", 200, 2200, viewId = "notes", atTop = true)
            rows.forEachIndexed { index, title ->
                val row = group("note_$index", 200 + index * 200, 400 + index * 200, parent = list)
                text(title, 210 + index * 200, parent = row)
                text("old", 300 + index * 200, parent = row)
                icon("Delete", 210 + index * 200, parent = row, left = 900, right = 1040)
            }
        }
        val harness = Harness(
            tagged(),
            listOf(
                call(
                    "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "remove", "control" to "Delete", "match" to "old",
                    "reason" to "delete the old notes", "category" to "deleting",
                ),
                call("fail", null, null, null, "reason" to "Stop."),
            ),
        )
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label == "Delete" }) { snapshot ->
            val tap = harness.screen.actions.last() as ScreenAction.Tap
            val row = snapshot.elements[snapshot.elements.indexOfFirst { it.key == tap.key }].parent!!
            rows.remove(snapshot.elements.first { it.parent == row && it.label != "Delete" }.label)
            tagged()
        }
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES)

        harness.run("Delete my old notes")

        val questions = harness.owner.confirmations.map { it.question }
        assertEquals(questions.joinToString(" | "), 2, questions.size)
        assertTrue(
            questions[0],
            questions[0].startsWith("This repeats it for every row that contains 'old'. The rows that show now: 'Note A', 'Note B', 'Note C', 'Note D', 'Note E' and 2 more. Delete 'Note A'"),
        )
        assertTrue(questions[1], "The rows that show now: 'Note F', 'Note G'. Delete 'Note F'" in questions[1])
        // Spec 12.4: "and 2 more" names no row, so no spoken yes covers them.
        assertEquals(listOf(false, true), harness.owner.confirmations.map { it.saidWhole })
        assertEquals(7, harness.screen.actions.count { it is ScreenAction.Tap })
    }

    // Behaviour 3: the audit reads the loop's record, so a claim over every matching row sees whether the list's end was reached.
    @Test
    fun theLoopsRecordGoesToTheAudit() = runTest {
        val harness = harness(
            listOf("old 1", "keep", "old 2"),
            repeatDelete,
            call("finish", null, null, null, "summary" to "Deleted.", "evidence" to listOf(mapOf("target" to mapOf("label" to "keep")))),
        )
        harness.owner.confirms += ConfirmEnd.YES

        harness.run("Delete my old notes")

        val audit = harness.model.audits.single().messages.joinToString { it.toString() }
        assertTrue(harness.model.audits.isNotEmpty())
        val text = harness.model.audits.single().messages.filterIsInstance<dev.kestrel.providers.chat.ChatMessage.User>()
            .flatMap { it.parts }.filterIsInstance<dev.kestrel.providers.chat.Part.Text>().joinToString { it.text }
        assertTrue(audit, "repeat did 2 rows" in text && "the list's end was reached" in text)
    }

    // A78: the safety check rates a row's "Delete" button as deleting, whatever the call declared. A loop that declares that
    // button's action as an edit, in the reading category, is refused before its first tap, and no row is deleted.
    @Test
    fun aDeleteDeclaredAsAnEditIsRefusedBeforeItsFirstTap() = runTest {
        val harness = harness(
            listOf("old 1", "keep", "old 2"),
            call(
                "repeat", null, null, null, "list" to mapOf("label" to "Notes"), "effect" to "edit", "control" to "Delete", "match" to "old",
                "reason" to "tidy the old notes", "category" to "reading",
            ),
            call("fail", null, null, null, "reason" to "Stopped"),
        )
        harness.owner.confirms += ConfirmEnd.YES

        harness.run("Tidy my old notes")

        assertEquals(0, harness.screen.actions.count { it is ScreenAction.Tap })
        val result = harness.requestText(1)
        assertTrue(result, "repeat did 0 rows" in result && "it stopped: refused" in result)
    }
}
