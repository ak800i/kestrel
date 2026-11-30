package dev.kestrel.app.orchestrator

import dev.kestrel.commands.Command
import dev.kestrel.commands.CommandParser
import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.PhoneCommand
import dev.kestrel.commands.Target
import dev.kestrel.commands.TextCommand
import dev.kestrel.commands.WorkProfile
import dev.kestrel.conversation.model.InputIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The routing of "open X" (design spec, section 9.5): with Kestrel's name the words go to the conversation whole; without
 * it, "open X" is an instant command only when X names an installed app, and otherwise bare speech, which dictation types
 * and which starts no goal; only the follow-up window gives unnamed words to the conversation.
 */
class OpenRoutingTest {
    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    private val installed = InstalledApps(listOf(App("Gmail"), App("Clock"), App("Gmail", work = true)), WorkProfile.PRESENT)
    private val listening = Rules.next(State(mode = Mode.LISTENING), Event.Apps(installed)).state

    private fun heard(text: String, named: Boolean = false) = Event.Heard(text, named = named)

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
    fun anUnnamedOpenThatNamesNoAppIsBareSpeechAndStartsNoGoal() {
        for (text in listOf("Open Gmail and find emails from Turkish Airlines", "Open Gmail and reply", "Open Quorbex Zyntal.", "Open work Clock.")) {
            val step = Rules.next(listening, heard(text))

            // The executor types bare speech while dictation is on, and otherwise lets it act only as a strict bare label.
            assertEquals(text, Effect.RunCommand(1, Command.Bare.of(text), text), step.effects.last())
            assertFalse(text, step.effects.any { it is Effect.Converse })
        }
    }

    @Test
    fun whileDictatingANearMissOfAnAppsNameIsTypedAndAnExactNameStillOpensIt() {
        val dictated = Event.Heard("Open G mail", named = false, dictating = true)

        assertEquals(Effect.RunCommand(1, Command.Bare.of("Open G mail"), "Open G mail"), Rules.next(listening, dictated).effects.last())
        assertEquals(
            Effect.RunCommand(1, PhoneCommand.OpenApp("G mail", work = false), "Open G mail"),
            Rules.next(listening, heard("Open G mail")).effects.last(),
        )
        assertEquals(
            Effect.RunCommand(1, PhoneCommand.OpenApp("Gmail", work = false), "Open Gmail"),
            Rules.next(listening, Event.Heard("Open Gmail", named = false, dictating = true)).effects.last(),
        )
    }

    @Test
    fun withTheNameTheWholeWordsGoToTheConversation() {
        for (text in listOf("open Gmail and find emails from Turkish Airlines", "open Quorbex Zyntal", "open Gmail")) {
            val said = heard("Kestrel, $text", named = true)

            val step = Rules.next(listening, said)

            assertEquals(text, Work.IDLE, step.state.work)
            assertEquals(text, Effect.Converse(InputIntent.Command(text), said), step.effects.last())
        }
    }

    @Test
    fun inTheFollowUpWindowAnUnnamedOpenGoesToTheConversation() {
        val window = listening.copy(work = Work.FOLLOWING_UP)
        val said = heard("Open Gmail and find emails from Turkish Airlines")

        assertEquals(Effect.Converse(InputIntent.Command(said.text), said), Rules.next(window, said).effects.last())
    }

    @Test
    fun whileACommandRunsAnOpenThatNamesNoAppIsDroppedAsBareSpeech() {
        val running = listening.copy(work = Work.RUNNING_COMMAND, command = 1, running = Command.Tap(Target.Label("Send")), heard = "tap Send")
        val text = "Open Gmail and reply"

        // Bare speech is dropped without a word, as it may be people talking; a command says that Kestrel is busy.
        assertEquals(listOf(Effect.Show(Feedback.Heard(text))), Rules.next(running, heard(text)).effects)
        assertEquals(
            listOf(Effect.Show(Feedback.Heard("Open Gmail")), Effect.Show(Feedback.CommandBusy)),
            Rules.next(running, heard("Open Gmail")).effects,
        )
        // During dictation, bare speech says so too, because it would have been typed.
        val dictating = running.copy(running = TextCommand.NewLine)
        assertEquals(Effect.Show(Feedback.CommandBusy), Rules.next(dictating, heard(text)).effects.last())
    }

    @Test
    fun theSpokenPunctuationOfDictationStaysAsTheParserReadsIt() {
        val none = listening.copy(apps = InstalledApps(emptyList(), WorkProfile.ABSENT))
        for (text in listOf("open quote", "Open quote hello close quote")) {
            assertEquals(text, Effect.RunCommand(1, checkNotNull(CommandParser.parse(text)), text), Rules.next(none, heard(text)).effects.last())
        }
    }

    @Test
    fun typedWordsNeverReachTheInstantCommandsSoAnOpenGoesToTheConversationWhole() {
        for (text in listOf("Open Gmail and find emails from Turkish Airlines", "Open Quorbex Zyntal.", "Open Gmail.")) {
            assertEquals(text, InputIntent.Command(text), Requests.typed(text))
        }
    }
}
