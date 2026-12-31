package dev.kestrel.app.conversation

import dev.kestrel.app.listen.CalledNames
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.model.InputIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The owner's typed words on Kestrel's own screen (design 12.2 of sub-project 7). */
class TypedInputsTest {
    private val idle = ConversationView()

    // The open question of the conversation's view, number 3.
    private fun asking(kind: QuestionKind) = ConversationView(asking = kind, question = 3)

    @Test
    fun withoutAQuestionKestrelsOwnRequestsAreReadWithoutTheNameAndTheRestIsACommand() {
        assertEquals(InputIntent.Command("Read my latest SMS"), TypedInputs.read("  Read my latest SMS ", idle))
        assertEquals(InputIntent.NewConversation, TypedInputs.read("new conversation", idle))
        assertEquals(InputIntent.DeleteHistory, TypedInputs.read("delete history", idle))
        assertEquals(InputIntent.Continue, TypedInputs.read("continue", idle))
        assertEquals(InputIntent.Stop, TypedInputs.read("stop", idle))
        assertNull(TypedInputs.read("   ", idle))
        // Spec 22.6.3 (plan 8F): a skill's start is a command whole, its `/` with it, also when its words are Kestrel's own
        // requests'; a `/` that starts no skill leaves ordinary words.
        assertEquals(InputIntent.Command("/notes remember that the gate is blue"), TypedInputs.read("/notes remember that the gate is blue ", idle))
        assertEquals(InputIntent.Command("/stop"), TypedInputs.read("/stop", idle))
        assertEquals(InputIntent.Stop, TypedInputs.read("/Stop", idle))
    }

    // Plan 7D's typed reading: only the exact name counts, and the voice's own requests stay the owner's words.
    @Test
    fun onlyTheExactNameCountsAndTheVoicesOwnRequestsStayTheOwnersWords() {
        assertEquals(InputIntent.Command("read my latest SMS"), TypedInputs.read("Kestrel, read my latest SMS", idle))
        assertEquals(InputIntent.Command("Kestral, open Viber"), TypedInputs.read("Kestral, open Viber", idle))
        assertEquals(InputIntent.Command("never mind"), TypedInputs.read("never mind", idle))
        assertEquals(InputIntent.Command("forget it"), TypedInputs.read("forget it", idle))
        assertEquals(InputIntent.Command("turn off"), TypedInputs.read("turn off", idle))
        assertEquals(InputIntent.Stop, TypedInputs.read("Stop it, Kestrel", idle))
        // Spec 8.3: the owner's own name for Kestrel is the name too, and a skill's `/name` is none.
        val names = CalledNames(own = "Tovari")
        assertEquals(InputIntent.Command("read my latest SMS"), TypedInputs.read("tovari, read my latest SMS", idle, names))
        assertEquals(InputIntent.Stop, TypedInputs.read("Stop it, Tovari", idle, names))
        assertEquals(InputIntent.Command("/tovari the gate"), TypedInputs.read("/tovari the gate", idle, names))
        // Typed words are his, unless he clearly calls Kestrel.
        assertEquals(InputIntent.Command("Tovari weather"), TypedInputs.read("Tovari weather", idle, names))
        assertEquals(InputIntent.Command("Tovari"), TypedInputs.read("Tovari", idle, names))
        assertEquals(InputIntent.UpdateKestrel, TypedInputs.read("Tovari, update Tovari", idle, names))
        assertEquals(InputIntent.Answer(ChannelAnswer.Text("Tovari"), question = 3), TypedInputs.read("Tovari", asking(QuestionKind.FREE), names))
        assertEquals(InputIntent.Answer(ChannelAnswer.Text("Tovari, the shop"), question = 3), TypedInputs.read("Tovari, the shop", asking(QuestionKind.MEMORY), names))
        assertEquals(InputIntent.Answer(ChannelAnswer.Yes, question = 3), TypedInputs.read("Yes, Tovari", asking(QuestionKind.YES_NO), names))
        assertEquals(InputIntent.Command("tovari, read my latest SMS"), TypedInputs.read("tovari, read my latest SMS", idle))
    }

    // Design D2 of plan 7D: an answer names the question that it answers, so that it never answers a later one.
    @Test
    fun whileAQuestionWaitsTheWordsAnswerItAsTheVoiceReadsThemAndNameIt() {
        assertEquals(InputIntent.Answer(ChannelAnswer.Yes, question = 3), TypedInputs.read("Yes", asking(QuestionKind.YES_NO)))
        assertEquals(InputIntent.Answer(ChannelAnswer.No, question = 3), TypedInputs.read("no", asking(QuestionKind.DELETE_HISTORY)))
        assertEquals(InputIntent.Answer(ChannelAnswer.Text("Mila Petrović"), question = 3), TypedInputs.read("Mila Petrović", asking(QuestionKind.FREE)))
        assertEquals(InputIntent.Answer(ChannelAnswer.Text("nothing"), question = 3), TypedInputs.read("nothing", asking(QuestionKind.FREE)))
        assertEquals(InputIntent.Answer(ChannelAnswer.Pick(2), question = 3), TypedInputs.read("2", asking(QuestionKind.PICK)))
        assertEquals(InputIntent.Answer(ChannelAnswer.Text("/notes the gate"), question = 3), TypedInputs.read("/notes the gate", asking(QuestionKind.FREE)))
        assertEquals(InputIntent.Answer(ChannelAnswer.Yes, question = 3), TypedInputs.read("continue", asking(QuestionKind.CONTINUE_GOAL)))
        // "Stop" and "cancel" stop the goal also while it asks.
        assertEquals(InputIntent.Stop, TypedInputs.read("cancel", asking(QuestionKind.FREE)))
    }

    // Plan 8E: typed words in a memory question are the edited entry, and "yes" and "no" are the answers.
    @Test
    fun typedWordsInAMemoryQuestionAreTheEditedEntry() {
        assertEquals(InputIntent.Answer(ChannelAnswer.Yes, question = 3), TypedInputs.read("Yes", asking(QuestionKind.MEMORY)))
        assertEquals(InputIntent.Answer(ChannelAnswer.Text("mom → contact Mama"), question = 3), TypedInputs.read("mom → contact Mama", asking(QuestionKind.MEMORY)))
        // The last round takes no more edits: its other words are a command, as for a yes-or-no question.
        assertEquals(InputIntent.Answer(ChannelAnswer.No, question = 3), TypedInputs.read("No", asking(QuestionKind.MEMORY_FINAL)))
        assertEquals(InputIntent.Command("mom → contact Mama"), TypedInputs.read("mom → contact Mama", asking(QuestionKind.MEMORY_FINAL)))
    }

    @Test
    fun aTypedAnswerDeclinesThatConfirmationButACorrectionSteersTheTask() {
        val view = asking(QuestionKind.CONFIRM)
        for (answer in listOf("no", "Yes.", "confirm", "send it")) {
            assertEquals(InputIntent.Answer(ChannelAnswer.No, question = 3), TypedInputs.read(answer, view))
        }
        assertEquals(InputIntent.Command("no, to Marko"), TypedInputs.read("no, to Marko", view))
    }
}
