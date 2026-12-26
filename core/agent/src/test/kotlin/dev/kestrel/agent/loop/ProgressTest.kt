package dev.kestrel.agent.loop

import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.tools.Tools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Spec 11.7 as amended by plan 9A, Task 7: progress is something new to the run. The fingerprints here stand for
// observations' contents; `FingerprintTest` covers what makes two of them the same.
class ProgressTest {
    // Behaviours 2 and 8: another screen is progress the first time that the run sees it; the first screen counts as seen.
    @Test
    fun anotherScreenIsProgressOnlyTheFirstTimeTheRunSeesItAndTheFirstScreenCountsAsSeen() {
        val progress = Progress(first = DAY)

        assertTrue(progress.record(Tools.TAP, Outcome.AnotherScreen("Meeting A"), MEETING_A))
        assertFalse(progress.record(Tools.BACK, Outcome.AnotherScreen("Friday"), DAY))
        assertFalse(progress.record(Tools.TAP, Outcome.AnotherScreen("Meeting A"), MEETING_A))
        assertEquals(2, progress.withoutProgress)
        assertTrue(progress.record(Tools.TAP, Outcome.AnotherScreen("Meeting B"), MEETING_B))
        assertEquals(0, progress.withoutProgress)
    }

    @Test
    fun aStepWithoutChangeOrWithAFailureIsNoProgress() {
        val progress = Progress(first = DAY)

        assertFalse(progress.record(Tools.TAP, Outcome.NothingChanged, DAY))
        assertFalse(progress.record(Tools.TAP, Outcome.Failed("the element is gone"), DAY))
        assertEquals(2, progress.withoutProgress)
    }

    // A change elsewhere is progress when it brings content that the run has not seen, and never a scroll's or a swipe's:
    // their purpose is to move their target. What a scroll showed counts as seen all the same.
    @Test
    fun aChangeElsewhereIsProgressOnlyWithNewContentAndNeverAScrollsOrASwipes() {
        val progress = Progress(first = DAY)

        assertTrue(progress.record(Tools.TAP, Outcome.ChangedElsewhere, "day with a reminder"))
        assertFalse(progress.record(Tools.TAP, Outcome.ChangedElsewhere, DAY))
        assertFalse(progress.record(Tools.SCROLL, Outcome.ChangedElsewhere, "day at another minute"))
        assertFalse(progress.record(Tools.SWIPE, Outcome.ChangedElsewhere, "day at a third minute"))
        assertFalse(progress.record(Tools.TAP, Outcome.ChangedElsewhere, "day at another minute"))
        assertEquals(4, progress.withoutProgress)
    }

    // Plan 9C, Task 22: a swipe across the screen moves no element; on the A71 the swipe that opened every Quick Settings
    // tile from the shade's quick row was the step's whole purpose, and the runs switched to the versatile model. Its
    // change elsewhere with new content is progress; an element's scroll or swipe still never is.
    @Test
    fun aSwipeAcrossTheScreenWithNewContentIsProgress() {
        val progress = Progress(first = DAY)

        assertTrue(progress.record(Tools.SWIPE, Outcome.ChangedElsewhere, "every tile", targeted = false))
        assertFalse(progress.record(Tools.SWIPE, Outcome.ChangedElsewhere, "every tile", targeted = false))
        assertFalse(progress.record(Tools.SWIPE, Outcome.ChangedElsewhere, "a list's next rows", targeted = true))
        assertFalse(progress.record(Tools.SCROLL, Outcome.ChangedElsewhere, "a list's last rows", targeted = false))
    }

    // Kestrel confirmed in a fresh snapshot that the action did what it aimed at, so repeated real work is progress: a
    // switch turned back, a list scrolled back over rows that the run has seen.
    @Test
    fun aConfirmedChangeOfTheTargetIsProgressAlsoOnContentThatTheRunHasSeen() {
        val progress = Progress(first = "switch off")

        assertTrue(progress.record(Tools.TAP, Outcome.TargetChanged, "switch on"))
        assertTrue(progress.record(Tools.TAP, Outcome.TargetChanged, "switch off"))
        assertTrue(progress.record(Tools.SCROLL, Outcome.TargetChanged, "switch on"))
    }

    // A screen that the run saw without a counted step (the screen after a pause, or after a step that broke a rule) is
    // no news later, and seeing it counts nothing.
    @Test
    fun aScreenThatTheRunSawWithoutACountedStepIsNoNewsLater() {
        val progress = Progress(first = DAY)
        progress.saw(MEETING_A)

        assertEquals(0, progress.withoutProgress)
        assertFalse(progress.record(Tools.TAP, Outcome.AnotherScreen("Meeting A"), MEETING_A))
    }

    @Test
    fun aDataResultCountsOnlyWhenItDiffersFromEveryEarlierResultOfTheSameTool() {
        val progress = Progress(first = DAY)
        assertTrue(progress.record(Tools.LIST_SMS, Outcome.DataOk(2), dataText = "a\nb"))
        assertFalse(progress.record(Tools.LIST_SMS, Outcome.DataOk(2), dataText = "a\nb"))
        assertTrue(progress.record(Tools.LIST_CALLS, Outcome.DataOk(2), dataText = "a\nb"))
        assertTrue(progress.record(Tools.LIST_SMS, Outcome.DataEmpty, dataText = "No items."))
    }

    // Behaviour 6: answers, added elements, a moved slider and the owner's step are progress as before, on any screen.
    @Test
    fun answersAddedElementsAndTheOwnersStepAreProgressAndRefusalsAreNot() {
        val progress = Progress(first = DAY)
        assertTrue(progress.record(Tools.ASK_USER, Outcome.Answered))
        assertFalse(progress.record(Tools.ASK_USER, Outcome.NoAnswer))
        assertFalse(progress.record(Tools.TAP, Outcome.Refused("blocked", rule = null), DAY))
        assertFalse(progress.record(Tools.TAP, Outcome.CheckFailed("the field changed"), DAY))
        assertFalse(progress.record(Tools.TAP, Outcome.Uncertain, DAY))
        assertTrue(progress.record(Tools.LOOK_CLOSER, null, DAY, added = true))
        assertTrue(progress.record(Tools.TAP, null, DAY, ownerDidIt = true))
    }

    @Test
    fun aSliderThatMovedIsProgressAndOneThatStayedIsNot() {
        val progress = Progress(first = DAY)
        assertFalse(progress.record(Tools.SET_SLIDER, Outcome.SliderAt(50, moved = false), DAY))
        assertTrue(progress.record(Tools.SET_SLIDER, Outcome.SliderAt(50, moved = true), DAY))
    }

    // Plan 9B, A85: each song added to a queue from the same menu went back to a screen that the run had seen, while each
    // step marked one more checklist item done, and the run ended as stuck after 12 of its 32 steps. An item done for the
    // first time in the run is progress; marking it again, or an item that was done when the run began, is none.
    @Test
    fun anItemDoneForTheFirstTimeIsProgressOnAScreenThatTheRunHasSeen() {
        val progress = Progress(first = DAY, done = setOf("c1"))

        assertTrue(progress.record(Tools.TAP, Outcome.AnotherScreen("Day"), DAY, done = setOf("c1", "c2")))
        assertFalse(progress.record(Tools.TAP, Outcome.AnotherScreen("Day"), DAY, done = setOf("c1", "c2")))
        assertFalse(progress.record(Tools.TAP, Outcome.AnotherScreen("Day"), DAY, done = setOf("c1")))
        assertFalse(progress.record(Tools.TAP, Outcome.AnotherScreen("Day"), DAY, done = setOf("c1", "c2")))
        assertEquals(3, progress.withoutProgress)
        assertTrue(progress.record(Tools.TAP, Outcome.AnotherScreen("Day"), DAY, done = setOf("c1", "c2", "c3")))
    }

    // Review of A85: an item that a step did is progress only when the step itself had an effect, so a looping model cannot
    // reset the count by marking items done on steps that change nothing.
    @Test
    fun anItemDoneOnAStepWithoutAnEffectIsNoProgress() {
        val progress = Progress(first = DAY)

        assertFalse(progress.record(Tools.TAP, Outcome.NothingChanged, DAY, done = setOf("c1")))
        assertFalse(progress.record(Tools.TAP, Outcome.Uncertain, DAY, done = setOf("c2")))
        assertTrue(progress.record(Tools.SEARCH_CONVERSATIONS, Outcome.DataEmpty, dataText = "none", done = setOf("c3")))
        assertFalse(progress.record(Tools.SEARCH_CONVERSATIONS, Outcome.DataEmpty, dataText = "none", done = setOf("c4")))
        assertEquals(1, progress.withoutProgress)
        assertTrue(progress.record(Tools.TAP, Outcome.ChangedElsewhere, DAY, done = setOf("c5")))
    }

    @Test
    fun aScrollWithoutAToolbarTitleChangesTheTargetNotTheScreen() {
        // Review A3-M1: on a screen without a toolbar title, rule 3 would pick the first visible row, which a scroll
        // changes; D6 compares titles without rule 3, so the scroll is progress on the target.
        fun page(vararg rows: String) = ScreenBuilder.screen("com.example.list") {
            val list = list(null, 0, 2400, viewId = "list")
            rows.forEachIndexed { index, row -> text(row, 10 + index * 130, parent = list) }
        }
        val outcome = Changes.outcome(page("Row 1", "Row 2", "Row 3"), page("Row 4", "Row 5", "Row 6"), page("Row 1").elements[0].key)

        assertEquals(Outcome.TargetChanged, outcome)
        assertTrue(Progress(first = "rows 1 to 3").record(Tools.SCROLL, outcome, "rows 4 to 6"))
    }

    private companion object {
        const val DAY = "the day"
        const val MEETING_A = "meeting A"
        const val MEETING_B = "meeting B"
    }
}
