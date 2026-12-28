package dev.kestrel.screen.read

import dev.kestrel.screen.model.ClippedNode
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenJson
import dev.kestrel.screen.model.TextBounds
import dev.kestrel.screen.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotBuilderTest {
    private val builder = SnapshotBuilder(clock = { 1_000L })

    private fun build(vararg windows: FakeWindow) = builder.build(windows.toList())

    @Test
    fun layoutsWithoutTextOrActionsAreLeftOutAndATappableRowIsNamedAfterItsText() {
        val row = FakeNode(
            clickable = true,
            className = "android.widget.LinearLayout",
            children = listOf(
                FakeNode(text = "Ana Petrović", className = "android.widget.TextView"),
                FakeNode(text = "Online", className = "android.widget.TextView"),
            ),
        )

        val elements = build(FakeWindow(FakeNode(className = "android.widget.FrameLayout", children = listOf(row)))).snapshot.elements

        assertEquals(listOf("Ana Petrović Online", "Ana Petrović", "Online"), elements.map { it.label })
        assertEquals(listOf(null, 0, 0), elements.map { it.parent })
        assertNull("the row's own text", elements[0].text)
    }

    // One UI's recent settings searches: a tappable chip holds its own Delete button, which takes its own taps, so the
    // chip is named after its text alone, as the observation shows it, and a tap on it is no deletion (plan 9C, Task 22).
    @Test
    fun aTappableRowIsNotNamedAfterAnActionableElementInsideIt() {
        val chip = FakeNode(
            clickable = true,
            className = "android.widget.LinearLayout",
            children = listOf(
                FakeNode(text = "screen timeout", className = "android.widget.TextView"),
                FakeNode(contentDescription = "Delete screen timeout", clickable = true, className = "android.widget.ImageView"),
            ),
        )

        val elements = build(FakeWindow(FakeNode(className = "android.widget.FrameLayout", children = listOf(chip)))).snapshot.elements

        assertEquals(listOf("screen timeout", "screen timeout", "Delete screen timeout"), elements.map { it.label })
    }

    // A node that the snapshot leaves out keeps only its view ID and its place among the elements: before, between or after.
    @Test
    fun aLeftOutNodeKeepsItsViewIdAndItsPlaceButNoLabel() {
        fun row(id: String, bounds: IntRect, visible: Boolean = true) = FakeNode(
            viewId = "dev.app:id/$id", clickable = true, bounds = bounds, visible = visible,
            children = listOf(FakeNode(text = "secret $id", bounds = bounds)),
        )
        val root = FakeNode(
            className = "android.widget.FrameLayout", bounds = IntRect(0, 0, 1000, 1000),
            children = listOf(row("above", IntRect(0, 0, 0, 0)), row("first", IntRect(0, 0, 1000, 100)), row("hidden", IntRect(0, 100, 1000, 200), visible = false), row("last", IntRect(0, 200, 1000, 300)), row("below", IntRect(0, 2000, 1000, 2100))),
        )
        val snapshot = build(FakeWindow(root, bounds = IntRect(0, 0, 1000, 1000))).snapshot
        val labels = snapshot.elements.map { it.label }
        assertEquals(listOf("secret first", "secret first", "secret last", "secret last"), labels)
        assertEquals(
            listOf(ClippedNode("dev.app:id/above", 0), ClippedNode("dev.app:id/hidden", 2), ClippedNode("dev.app:id/below", 4)),
            snapshot.windows.single().clipped,
        )
        assertTrue(snapshot.toString(), "secret" !in ScreenJson.encode(snapshot).substringAfter("\"clipped\"").substringBefore("]"))
    }

    @Test
    fun aListsItemsKeepTheRowsThatTheListGivesThem() {
        val items = (3..4).map { row ->
            FakeNode(clickable = true, className = "android.widget.LinearLayout", listRow = row, children = listOf(FakeNode(text = "Item", className = "android.widget.TextView")))
        }
        val list = FakeNode(className = "androidx.recyclerview.widget.RecyclerView", scrollable = true, children = items)

        val elements = build(FakeWindow(list)).snapshot.elements

        assertEquals(listOf(null, 3, null, 4, null), elements.map { it.listRow })
    }

    // Plan 9B, A79: a text keeps its line breaks, which separate a note's records, while its label and key stay on one line.
    @Test
    fun aTextKeepsItsLineBreaksAndItsLabelIsOneLine() {
        val note = FakeNode(text = "title|servings\r\nSoup|2  servings\u2028\n\n Pie|4 servings ", className = "android.widget.EditText", editable = true)
        val paragraph = FakeNode(text = "First line\nSecond line", className = "android.widget.TextView")

        val elements = build(FakeWindow(FakeNode(className = "android.widget.FrameLayout", children = listOf(note, paragraph)))).snapshot.elements

        assertEquals("title|servings\nSoup|2 servings\n\n\nPie|4 servings", elements.single { it.editable }.text)
        val shown = elements.single { it.className == "android.widget.TextView" }
        assertEquals("First line\nSecond line" to "First line Second line", shown.text to shown.label)
    }

    // Plan 9B, A85: each note of MarkorMergeNotes ended with a line break, which the field's value left out, so the merge put
    // one line break between the notes where their contents and a new line make two. A field's value keeps the line breaks
    // at its start and its end, which are part of what it holds; a text that only shows keeps dropping them.
    @Test
    fun aFieldsValueKeepsTheLineBreaksAtItsEnds() {
        val note = FakeNode(text = "\nFirst note\n", className = "android.widget.EditText", editable = true)
        val paragraph = FakeNode(text = "\nFirst line\n", className = "android.widget.TextView")

        val elements = build(FakeWindow(FakeNode(className = "android.widget.FrameLayout", children = listOf(note, paragraph)))).snapshot.elements

        assertEquals("\nFirst note\n", elements.single { it.editable }.text)
        assertEquals("First line", elements.single { it.className == "android.widget.TextView" }.text)
    }

    @Test
    fun aSliderIsActionableWithoutANameAndAProgressBarIsNot() {
        val slider = FakeNode(className = "android.widget.SeekBar", slider = true)
        // A determinate progress bar has a range too, but no action that moves it.
        val progress = FakeNode(className = "android.widget.ProgressBar", stateDescription = "40%")
        val root = FakeNode(className = "android.widget.LinearLayout", children = listOf(slider, progress))

        val elements = build(FakeWindow(root)).snapshot.elements

        assertEquals(listOf("android.widget.SeekBar", "android.widget.ProgressBar"), elements.map { it.className })
        assertEquals(listOf(true, false), elements.map { it.slider })
        assertEquals(listOf(true, false), elements.map { it.isActionable })
        assertFalse(elements.first().copy(enabled = false).isActionable)
    }

    // Re-checks of the eleventh and twelfth safety fixes, F1: the snapshot asks the app for the box of a text's characters
    // only for a group of digits whose view stands next to another one's on its visual line, after the walk, and keeps
    // the element's box as it is.
    @Test
    fun theTextBoxIsAskedOnlyForDigitGroupsWhoseViewsStandNextToEachOther() {
        val years = (0..3).map { FakeNode(text = "${2023 + it}", bounds = IntRect(it * 270, 300, it * 270 + 270, 400), characterBounds = IntRect(it * 270 + 65, 320, it * 270 + 205, 380)) }
        val alone = FakeNode(text = "2027", bounds = IntRect(0, 600, 270, 700), characterBounds = IntRect(65, 620, 205, 680))
        val others = listOf("Year", "12", "4111 1111", "1234567").mapIndexed { index, text -> FakeNode(text = text, bounds = IntRect(index * 270, 800, index * 270 + 270, 900)) }
        val root = FakeNode(className = "android.widget.TableLayout", children = years + alone + others)

        val result = build(FakeWindow(root))

        assertEquals((0..3).map { IntRect(it * 270 + 65, 320, it * 270 + 205, 380) } + List(5) { null }, result.snapshot.elements.map { it.textBounds })
        assertEquals(IntRect(0, 300, 270, 400), result.snapshot.elements.first().bounds)
        assertEquals(List(4) { 1 } + List(5) { 0 }, (years + alone + others).map { it.textBoundsRequests })
        assertEquals(4, result.textBoxes.requests)
    }

    // Plan 8C's fix round (SnapshotTest's text box that came and went): an answer without the character locations, which
    // Android gives a request that it answers from a prefetch still under way in the app, is asked once more, as a request
    // of its own; a second such answer leaves the view's box.
    @Test
    fun aTextBoxThatTheAppDidNotAnswerIsAskedOnceMore() {
        val once = FakeNode(text = "2023", bounds = IntRect(0, 300, 270, 400), characterBounds = IntRect(65, 320, 205, 380), unansweredRequests = 1)
        val twice = FakeNode(text = "2024", bounds = IntRect(270, 300, 540, 400), characterBounds = IntRect(335, 320, 475, 380), unansweredRequests = 2)

        val result = build(FakeWindow(FakeNode(className = "android.widget.LinearLayout", children = listOf(once, twice))))

        assertEquals(listOf(IntRect(65, 320, 205, 380), null), result.snapshot.elements.map { it.textBounds })
        assertEquals(listOf(2, 2), listOf(once, twice).map { it.textBoundsRequests })
        assertEquals(4, result.textBoxes.requests)
    }

    // Re-check of the twelfth safety fix, F1: a feed's counts, each beside a word, ask for no text box.
    @Test
    fun aFeedOfCountsAsksForNoTextBox() {
        val counts = (0 until 60).map { FakeNode(text = "${100 + it}", bounds = IntRect(200, it * 120, 320, it * 120 + 100)) }
        val rows = counts.mapIndexed { index, count ->
            FakeNode(className = "android.widget.LinearLayout", children = listOf(FakeNode(text = "Likes", bounds = IntRect(0, index * 120, 180, index * 120 + 100)), count))
        }

        val result = build(FakeWindow(FakeNode(className = "android.widget.ListView", children = rows)))

        assertEquals(0, counts.sumOf { it.textBoundsRequests })
        assertEquals(0, result.textBoxes.requests)
    }

    // Re-check of the twelfth safety fix, F1: a table of 40 years in touching cells asks for at most the cap, in reading
    // order, and the other cells keep their view's box.
    @Test
    fun aTableOfTouchingYearsStaysWithinTheCap() {
        val cells = (0 until 40).map { index ->
            val left = index % 4 * 270
            val top = index / 4 * 120
            FakeNode(text = "${2000 + index}", bounds = IntRect(left, top, left + 270, top + 100), characterBounds = IntRect(left + 65, top + 20, left + 205, top + 80))
        }

        val result = build(FakeWindow(FakeNode(className = "android.widget.TableLayout", children = cells)))

        assertEquals(TextBounds.MAX_REQUESTS, result.textBoxes.requests)
        assertEquals(TextBounds.MAX_REQUESTS, cells.sumOf { it.textBoundsRequests })
        assertEquals(List(TextBounds.MAX_REQUESTS) { true } + List(40 - TextBounds.MAX_REQUESTS) { false }, result.snapshot.elements.map { it.textBounds != null })
    }

    // Re-check of the twelfth safety fix, F1: an app whose UI thread is stalled is asked no further once the budget is
    // spent; the request under way ends first.
    @Test
    fun aStalledAppIsCutByTheTimeBudget() {
        val delay = TextBounds.BUDGET_MILLIS * 4 / 5
        val cells = (0..7).map { index ->
            FakeNode(text = "${2023 + index}", bounds = IntRect(index * 130, 300, index * 130 + 130, 400), characterBounds = IntRect(index * 130 + 30, 320, index * 130 + 100, 380), textBoundsDelayMillis = delay)
        }

        val result = build(FakeWindow(FakeNode(className = "android.widget.LinearLayout", children = cells)))

        assertTrue("${result.textBoxes}", result.textBoxes.requests in 1..2)
        assertEquals(result.textBoxes.requests, cells.sumOf { it.textBoundsRequests })
        assertTrue("${result.textBoxes}", result.textBoxes.millis < TextBounds.BUDGET_MILLIS + delay + 30)
    }

    @Test
    fun aSliderKeepsItsValueAndAnElementThatIsNoSliderHasNone() {
        val slider = FakeNode(className = "android.widget.SeekBar", contentDescription = "Display brightness", slider = true, sliderPercent = 80)
        val text = FakeNode(text = "80%", sliderPercent = 80)
        val root = FakeNode(className = "android.widget.LinearLayout", children = listOf(slider, text))

        val elements = build(FakeWindow(root)).snapshot.elements

        assertEquals(listOf(80, null), elements.map { it.sliderPercent })
    }

    @Test
    fun passwordTextNeverAppearsAndTheHintNamesTheField() {
        val field = FakeNode(text = "hunter2", hint = "Password", editable = true, password = true)

        val snapshot = build(FakeWindow(field)).snapshot

        assertNull(snapshot.elements.single().text)
        assertEquals("Password", snapshot.elements.single().label)
        assertFalse(ScreenJson.encode(snapshot).contains("hunter2"))
    }

    @Test
    fun aFieldThatTakesAPhoneNumberSaysSo() {
        val dialpad = FakeNode(hint = "Phone", editable = true, phone = true)
        val notes = FakeNode(hint = "Notes", editable = true)

        val elements = build(FakeWindow(FakeNode(children = listOf(dialpad, notes)))).snapshot.elements

        assertEquals(listOf(true, false), elements.filter { it.editable }.map { it.phone })
    }

    @Test
    fun aTextFieldKeepsItsNameAndItsKeyWhileTheOwnerTypes() {
        fun field(text: String?) = FakeNode(text = text, hint = "Message", className = "android.widget.EditText", editable = true)

        // Compose shows a text field's label, placeholder and character counter as texts inside the field.
        fun composeField(text: String?, vararg inside: String) =
            FakeNode(text = text, className = "android.widget.EditText", editable = true, children = inside.map { FakeNode(text = it) })

        fun element(node: FakeNode) = build(FakeWindow(node)).snapshot.elements.first()

        val typed = element(field("Hello Ana"))

        assertEquals("Message", typed.label)
        assertEquals("Hello Ana", typed.text)
        assertEquals(element(field(null)).key, typed.key)
        assertEquals("Name", element(composeField("Ana", "Name")).label)
        assertEquals(element(composeField(null, "Type a message", "0/160")).key, element(composeField("Hello", "Clear", "5/160")).key)
    }

    @Test
    fun aSupplementalDescriptionNamesAFieldBeforeItsHintButDoesNotReplaceAText() {
        // WebView and Chrome 157 give a form field's name as its supplemental description, and keep only the field's
        // placeholder or help text, such as a character counter, in the hint.
        fun field(hint: String) =
            FakeNode(text = "", hint = hint, supplementalDescription = "Email", className = "android.widget.EditText", editable = true)
        val select = FakeNode(text = "Serbia", supplementalDescription = "Country", className = "android.widget.Spinner", clickable = true)

        fun key(field: FakeNode) = build(FakeWindow(field)).snapshot.elements.single().key

        val elements = build(FakeWindow(FakeNode(children = listOf(field("email@example.com"), select)))).snapshot.elements

        assertEquals(listOf("Email", "Serbia"), elements.map { it.label })
        assertEquals(listOf("Email", "Country"), elements.map { it.supplementalDescription })
        assertEquals("dev.app||Email|EditText|0", key(field("0/280")))
        assertEquals(key(field("0/280")), key(field("5/280")))
    }

    @Test
    fun anUnlabeledButtonGetsANameFromItsViewId() {
        val button = FakeNode(viewId = "dev.app:id/compose_button", className = "android.widget.ImageButton", clickable = true)

        val element = build(FakeWindow(button)).snapshot.elements.single()

        assertNull(element.label)
        assertEquals("compose", element.suggestedName)
        assertEquals("dev.app|compose_button||ImageButton|0", element.key)
    }

    @Test
    fun similarSiblingsAreNumberedAndRepeatedKeysGetASuffix() {
        fun item() = FakeNode(text = "Item", viewId = "dev.app:id/row", className = "android.widget.TextView")
        val list = FakeNode(scrollable = true, className = "android.widget.ListView", children = listOf(item(), item()))
        val dialog = FakeNode(
            className = "android.widget.FrameLayout",
            children = listOf(
                FakeNode(contentDescription = "Group", children = listOf(FakeNode(text = "OK", className = "android.widget.Button"))),
                FakeNode(contentDescription = "Group", children = listOf(FakeNode(text = "OK", className = "android.widget.Button"))),
            ),
        )

        val keys = build(FakeWindow(FakeNode(children = listOf(list, dialog)))).snapshot.elements.map { it.key }

        assertEquals(
            listOf(
                "dev.app|||ListView|0",
                "dev.app|row|Item|TextView|0",
                "dev.app|row|Item|TextView|1",
                "dev.app||Group|View|0",
                "dev.app||OK|Button|0",
                "dev.app||Group|View|1",
                "dev.app||OK|Button|0~2",
            ),
            keys,
        )
    }

    @Test
    fun overlaysAreLeftOutAndTheTopWindowComesFirst() {
        val snapshot = build(
            FakeWindow(FakeNode(text = "App"), id = 1, layer = 1),
            FakeWindow(FakeNode(text = "Number badge", packageName = "dev.kestrel"), id = 2, layer = 9, isOverlay = true),
            FakeWindow(FakeNode(text = "Clock", packageName = "com.android.systemui"), id = 3, layer = 5, kind = WindowKind.SYSTEM),
        ).snapshot

        assertEquals(listOf(3, 1), snapshot.windows.map { it.id })
        assertEquals(listOf("Clock", "App"), snapshot.elements.map { it.label })
        assertEquals("com.android.systemui", snapshot.windows.first().packageName)
    }

    @Test
    fun invisibleSubtreesAndOffscreenNodesAreLeftOutAndBoundsAreClippedToTheWindow() {
        val root = FakeNode(
            children = listOf(
                FakeNode(text = "Hidden", visible = false, children = listOf(FakeNode(text = "Hidden child"))),
                FakeNode(text = "Below the window", bounds = IntRect(0, 3000, 100, 3100)),
                FakeNode(text = "Partly visible", bounds = IntRect(-50, 2350, 100, 2450)),
            ),
        )

        val elements = build(FakeWindow(root)).snapshot.elements

        assertEquals(listOf("Partly visible"), elements.map { it.label })
        assertEquals(IntRect(0, 2350, 100, 2400), elements.single().bounds)
    }

    @Test
    fun eachKeyLeadsBackToItsNode() {
        val button = FakeNode(text = "Send", clickable = true)

        val result = build(FakeWindow(FakeNode(children = listOf(button))))

        assertSame(button, result.nodes.getValue(result.snapshot.elements.single().key))
        assertEquals(1_000L, result.snapshot.takenAtMillis)
    }

    /**
     * The place check reads the windows that the events named as moving: here a dialog that slides over an app, under
     * the navigation bar's buttons. The first, the middle and the last actionable element of the whole snapshot would all
     * lie in windows that stand still.
     */
    @Test
    fun thePlaceCheckReadsTheElementsOfTheWindowsThatMayMove() {
        fun button(text: String, top: Int) = FakeNode(text = text, clickable = true, bounds = IntRect(0, top, 300, top + 100))
        val navigation = FakeWindow(FakeNode(children = listOf(button("Back", 2300), button("Home", 2300), button("Recents", 2300))), id = 1, kind = WindowKind.SYSTEM, layer = 3)
        val dialogButton = button("Delete", 1200)
        val dialog = FakeWindow(FakeNode(children = listOf(dialogButton)), id = 2, layer = 2)
        val app = FakeWindow(FakeNode(children = (0 until 5).map { button("Row $it", 300 + 120 * it) }), id = 3, layer = 1)
        val result = build(navigation, dialog, app)
        val live = LiveSnapshot(result.snapshot, result.nodes, result.anchors)
        // The dialog's button has moved 16 px since the snapshot; everything else stands still.
        val fresh = { node: NodeData -> if (node === dialogButton) node.bounds.copy(top = 1184, bottom = 1284) else node.bounds }

        assertFalse(live.inPlace(setOf(2), fresh))
        assertTrue(live.inPlace(setOf(1, 3), fresh))
        // An event of a window that the snapshot does not have counts as in place.
        assertTrue(live.inPlace(setOf(9), fresh))
    }

    @Test
    fun aWindowMayBeAtAMidwayPointOfATransitionOnlyWhereAndroidDoesNotRestAnAppsWindow() {
        val screen = RestingPlace(IntRect(0, 0, 1080, 2400), listOf(EdgeInsets(0, 132, 0, 63)))
        val arrived = FakeWindow(FakeNode(text = "Messages"), id = 1)
        // Where kestrel-api37 reported a chat that opened, part of the way in from the right (fix 95 of plan 8F).
        val sliding = FakeWindow(FakeNode(text = "Chat"), id = 2, bounds = IntRect(73, 0, 1153, 2400), layer = 1)
        val dialog = FakeWindow(FakeNode(text = "Delete?"), id = 3, bounds = IntRect(100, 900, 980, 1500), layer = 2)
        // An app that does not draw edge to edge, inside the status bar and the navigation bar.
        val inset = FakeWindow(FakeNode(text = "Settings"), id = 4, bounds = IntRect(0, 132, 1080, 2337), layer = 3)
        val result = build(arrived, sliding, dialog, inset)
        val live = LiveSnapshot(result.snapshot, result.nodes, result.anchors)

        assertFalse(live.mayBeMidway(1, screen))
        assertFalse(live.mayBeMidway(4, screen))
        assertTrue(live.mayBeMidway(2, screen))
        assertTrue(live.mayBeMidway(3, screen))
        assertFalse("A window that the snapshot does not have holds no position", live.mayBeMidway(9, screen))
    }

    @Test
    fun aWindowListWithoutAnActiveWindowWasGivenBetweenTwoScreens() {
        // What kestrel-api37b listed after a tap that opened an activity: only the status bar, and nothing active.
        val statusBar = FakeWindow(FakeNode(text = "9:41"), id = 1, kind = WindowKind.SYSTEM, active = false, focused = false)
        val app = FakeWindow(FakeNode(text = "SEND"), id = 2, layer = 1, active = true)
        // SystemUI's notification shade covers every app window and is the active one.
        val shade = FakeWindow(FakeNode(text = "Notifications"), id = 3, kind = WindowKind.SYSTEM, layer = 2, active = true)

        assertTrue(build(statusBar).let { LiveSnapshot(it.snapshot, it.nodes, it.anchors) }.betweenScreens)
        assertFalse(build(statusBar, app).let { LiveSnapshot(it.snapshot, it.nodes, it.anchors) }.betweenScreens)
        // What it listed for about 1.1 s while Settings started its page again in dark mode: the page's window without a tree.
        val empty = FakeWindow(null, id = 2, layer = 1, active = true)
        assertTrue(build(statusBar, empty).let { LiveSnapshot(it.snapshot, it.nodes, it.anchors) }.betweenScreens)
        assertFalse(build(statusBar, shade).let { LiveSnapshot(it.snapshot, it.nodes, it.anchors) }.betweenScreens)
    }

    @Test
    fun aWindowWithoutActionableElementsIsCheckedByItsRootsFirstVisibleChildren() {
        val banner = FakeNode(className = "android.widget.ImageView", bounds = IntRect(0, 100, 1080, 400))
        val hidden = FakeNode(visible = false, bounds = IntRect(0, 0, 10, 10))
        val toast = FakeWindow(FakeNode(children = listOf(hidden, banner)), id = 5)
        val result = build(toast)
        val live = LiveSnapshot(result.snapshot, result.nodes, result.anchors)

        assertEquals(listOf(banner), result.anchors.getValue(5).map { it.node })
        assertTrue(live.inPlace(setOf(5)) { it.bounds })
        assertFalse(live.inPlace(setOf(5)) { if (it === banner) IntRect(0, 140, 1080, 440) else it.bounds })
        assertFalse("A node that is gone has moved", live.inPlace(setOf(5)) { null })
    }

    @Test
    fun anElementKeepsItsTooltipAndItsScrollAxis() {
        val list = FakeNode(
            className = "androidx.recyclerview.widget.RecyclerView",
            scrollable = true,
            scrollAxis = dev.kestrel.screen.model.ScrollAxis.HORIZONTAL,
            children = listOf(FakeNode(contentDescription = "Share", tooltip = "Share with a friend", clickable = true)),
        )

        val elements = build(FakeWindow(list)).snapshot.elements

        assertEquals(dev.kestrel.screen.model.ScrollAxis.HORIZONTAL, elements.single { it.scrollable }.scrollAxis)
        assertEquals("Share with a friend", elements.single { it.clickable }.tooltip)
    }
}
