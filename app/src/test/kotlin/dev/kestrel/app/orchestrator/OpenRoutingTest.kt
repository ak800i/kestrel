package dev.kestrel.app.orchestrator

import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.PhoneCommand
import dev.kestrel.commands.WorkProfile
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.InputIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The routing of "open X" between the instant commands and the agent (design spec, section 9.5): it happens in the
 * Orchestrator's step that reads the transcript, before any command runs and before Kestrel says anything.
 */
class OpenRoutingTest {
    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    private val installed = InstalledApps(listOf(App("Gmail"), App("Clock"), App("Gmail", work = true)), WorkProfile.PRESENT)
    private val listening = Rules.next(State(mode = Mode.LISTENING), Event.Apps(installed)).state

    private fun heard(text: String) = Event.Heard(text, named = false)

    @Test
    fun theAppsThatListeningReadAreTheStatesAndNeverShowTheirNames() {
        assertEquals(installed, listening.apps)
        assertFalse(listening.toString(), "Gmail" in listening.toString())
        // A running command goes on.
        val running = listening.copy(work = Work.RUNNING_COMMAND, command = 1, running = PhoneCommand.OpenApp("Clock", work = false), heard = "open Clock")
        val newer = InstalledApps(listOf(App("Clock")), WorkProfile.ABSENT)
        assertEquals(Step(running.copy(apps = newer)), Rules.next(running, Event.Apps(newer)))
    }

    @Test
    fun anOpenThatNamesAnInstalledAppRunsAsAnInstantCommand() {
        val step = Rules.next(listening, heard("Open Gmail."))

        assertEquals(Work.RUNNING_COMMAND, step.state.work)
        assertEquals(Effect.RunCommand(1, PhoneCommand.OpenApp("Gmail", work = false), "Open Gmail."), step.effects.last())
        assertEquals(
            Effect.RunCommand(1, PhoneCommand.OpenApp("Gmail", work = true), "Open work Gmail."),
            Rules.next(listening, heard("Open work Gmail.")).effects.last(),
        )
    }

    @Test
    fun anOpenWithATaskAfterTheAppsNameGoesToTheConversationWhole() {
        val said = heard("Open Gmail and find emails from Turkish Airlines")

        val step = Rules.next(listening, said)

        assertEquals(
            Step(listening, listOf(Effect.Show(Feedback.Heard(said.text)), Effect.Converse(InputIntent.Command(said.text), said))),
            step,
        )
    }

    @Test
    fun anOpenThatNamesNoAppGoesToTheConversationAndNoCommandRuns() {
        for (text in listOf("Open Quorbex Zyntal.", "Please open Gmail and reply to Ana.", "Open work Clock.")) {
            val said = heard(text)

            val step = Rules.next(listening, said)

            assertEquals(text, Work.IDLE, step.state.work)
            assertEquals(text, 0, step.state.command)
            assertEquals(text, Effect.Converse(InputIntent.Command(text), said), step.effects.last())
        }
    }

    @Test
    fun theRoutingWorksWhereverTheInstantCommandsWorkAndNowhereElse() {
        val said = heard("Open Quorbex Zyntal.")
        val handedOver = listening.copy(mode = Mode.PAUSED, conversation = VoiceView(open = true, goal = GoalPhase.HANDED_OVER))

        assertEquals(Effect.Converse(InputIntent.Command(said.text), said), Rules.next(handedOver, said).effects.last())
        // Paused, unnamed speech reaches neither the instant commands nor the conversation, as before.
        assertEquals(Step(listening.copy(mode = Mode.PAUSED)), Rules.next(listening.copy(mode = Mode.PAUSED), said))
    }

    @Test
    fun theSpokenPunctuationOfDictationStaysACommand() {
        val step = Rules.next(listening.copy(apps = InstalledApps(emptyList(), WorkProfile.ABSENT)), heard("open quote"))

        assertEquals(Work.RUNNING_COMMAND, step.state.work)
        assertFalse(step.effects.any { it is Effect.Converse })
    }

    @Test
    fun typedWordsNeverReachTheInstantCommandsSoAnOpenGoesToTheConversationWhole() {
        for (text in listOf("Open Gmail and find emails from Turkish Airlines", "Open Quorbex Zyntal.", "Open Gmail.")) {
            assertEquals(text, InputIntent.Command(text), Requests.typed(text))
        }
    }
}
