package dev.kestrel.app.listen

import dev.kestrel.voice.listen.MicrophoneWay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The four settings side by side (design spec, section 8.11): the same number of names for each, and a missed one counts. */
@OptIn(ExperimentalCoroutinesApi::class)
class SoundComparisonTest {
    private inner class FakeTeaching : NameTeaching {
        override val names = flowOf(CalledNames())
        override val lesson = MutableStateFlow(NameLessonState(failure = NameFailure.FAILED))
        override val pending = MutableStateFlow(false)
        var starts = NameLessonState(NamePhase.CHECKING)

        override fun start(teach: Boolean) {
            assertEquals("only a check", false, teach)
            lesson.value = starts
        }

        override fun again() = Unit

        override fun end() {
            lesson.value = NameLessonState()
        }

        override suspend fun call(text: String): NameRefusal? = null

        override suspend fun forget() = Unit

        // Two names in a row give the same answer.
        fun hears() {
            lesson.value = lesson.value.let { it.copy(check = NameAnswer(heard = true, paused = true), checksHeard = it.checksHeard + 1) }
        }
    }

    private val teaching = FakeTeaching()
    private val now = MutableStateFlow(HearingNow(recording = true))
    private var trial: OverSoundChoice? = null
    private var allowed = true
    private var plays = true

    // As PhoneOverMedia answers a choice.
    private fun tryOut(choice: OverSoundChoice?) {
        trial = choice
        val filter = when {
            choice?.filter != true -> FilterNow.OFF
            allowed -> FilterNow.WORKS
            else -> FilterNow.ASKS
        }
        val way = if (choice?.callMicrophone == true && filter != FilterNow.WORKS) MicrophoneWay.CALL else MicrophoneWay.USUAL
        now.value = HearingNow(recording = true, plays = plays && choice != null, way = way, filter = filter)
    }

    private fun TestScope.comparison() = SoundComparison(backgroundScope, teaching, ::tryOut, now)

    // He says each name that the page asks for, and Kestrel hears the first [heard] of each setting.
    private fun TestScope.owner(comparison: SoundComparison, heard: Map<SoundCase, Int>) = backgroundScope.launch {
        comparison.state.collect { if (it.say in 1..heard.getOrDefault(it.case, 0)) teaching.hears() }
    }

    private fun TestScope.compared(comparison: SoundComparison): ComparisonState {
        comparison.start()
        var end: ComparisonState? = null
        backgroundScope.launch { end = comparison.state.first { it.case == null && (it.heard.isNotEmpty() || it.problem != null) } }
        advanceUntilIdle()
        testScheduler.advanceTimeBy(300_000)
        return checkNotNull(end)
    }

    @Test
    fun eachSettingGetsItsCountAndTheOwnersSwitchesComeBack() = runTest {
        val comparison = comparison()
        val heard = mapOf(SoundCase.BOTH_OFF to 0, SoundCase.CALL_MICROPHONE to 2, SoundCase.FILTER to 5, SoundCase.BOTH_ON to 4)
        owner(comparison, heard)

        assertEquals(ComparisonState(heard = heard), compared(comparison))
        assertEquals("the switches count again", null, trial)
        assertEquals("the check ended", NamePhase.OFF, teaching.lesson.value.phase)
    }

    @Test
    fun aSettingThatCannotWorkHasNoCountInsteadOfAWrongOne() = runTest {
        allowed = false
        val comparison = comparison()
        owner(comparison, SoundCase.entries.associateWith { 5 })

        assertEquals(
            mapOf(SoundCase.BOTH_OFF to 5, SoundCase.CALL_MICROPHONE to 5, SoundCase.FILTER to null, SoundCase.BOTH_ON to 5),
            compared(comparison).heard,
        )
    }

    @Test
    fun withoutMusicOrTheMicrophoneItSaysWhyAndCountsNothing() = runTest {
        plays = false
        assertEquals(ComparisonState(problem = ComparisonProblem.NOTHING_PLAYS), compared(comparison()))

        plays = true
        teaching.starts = NameLessonState(failure = NameFailure.BUSY)
        assertEquals(ComparisonState(problem = ComparisonProblem.BUSY), compared(comparison()))
        assertEquals(null, trial)
    }

    @Test
    fun losingTheSoundDuringATrialDoesNotCreditTheUsualMicrophoneToTheFilter() = runTest {
        val comparison = comparison()
        backgroundScope.launch {
            comparison.state.first { it.case == SoundCase.FILTER && it.say == 1 }
            allowed = false
            tryOut(trial)
        }
        owner(comparison, SoundCase.entries.associateWith { 5 })

        assertEquals(
            mapOf(SoundCase.BOTH_OFF to 5, SoundCase.CALL_MICROPHONE to 5, SoundCase.FILTER to null, SoundCase.BOTH_ON to 5),
            compared(comparison).heard,
        )
    }

    @Test
    fun aCheckInterruptedWhileLoadingGivesTheSwitchesBack() = runTest {
        teaching.starts = NameLessonState(NamePhase.LOADING)
        assertEquals(ComparisonState(problem = ComparisonProblem.FAILED), compared(comparison()))
        assertEquals(null, trial)
    }

    @Test
    fun leavingThePageEndsItAtOnceAndKeepsWhatItCounted() = runTest {
        val comparison = comparison()
        owner(comparison, mapOf(SoundCase.BOTH_OFF to 3))
        comparison.start()
        backgroundScope.launch { comparison.state.first { it.case == SoundCase.CALL_MICROPHONE && it.say == 1 }.also { comparison.end() } }
        testScheduler.advanceTimeBy(300_000)
        runCurrent()

        assertEquals(ComparisonState(heard = mapOf(SoundCase.BOTH_OFF to 3)), comparison.state.value)
        assertEquals(null, trial)
        assertEquals(NamePhase.OFF, teaching.lesson.value.phase)
    }
}
