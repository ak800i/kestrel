package dev.kestrel.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D13's allowance by verbs in a command position (decision 6; research r52), with the requests that allow nothing. */
class TaskAllowanceTest {
    private fun allowed(request: String, knownNames: Set<String> = emptySet()) = TaskAllowance.from(request, knownNames).categories

    @Test
    fun onlySendingCallsAndDeletingCarryToALaterCommand() {
        assertEquals(setOf(Category.SENDING, Category.CALLS, Category.DELETING), TaskAllowance.carried(Category.entries.toSet()).categories)
        assertEquals(TaskAllowance.NONE, TaskAllowance.carried(Category.entries.toSet() - TaskAllowance.CARRIES))
    }

    // Plan 8H, decision 21: the owner's command asks for a memory write by a verb of remembering in a command position, never
    // by a reminder, a question, a negation, "forget" without an object, or the words of a message; it never carries.
    @Test
    fun rememberingIsAskedOnlyByAVerbOfRememberingInACommandPosition() {
        fun remembers(request: String) = Category.REMEMBERING in allowed(request)

        assertTrue("remember that", remembers("remember that the gate code is blue"))
        assertTrue("after kestrel", remembers("Kestrel, remember Ana's number"))
        assertTrue("after and", remembers("open Viber and remember that Ana is my sister"))
        assertTrue("keep in mind", remembers("keep in mind I prefer Waze"))
        assertTrue("note that", remembers("note that I take Waze"))
        assertTrue("forget an object", remembers("forget my old address, it's Main Street 5 now"))
        assertTrue("zapamti da", remembers("zapamti da je kapija plava"))
        assertTrue("Cyrillic", remembers("запамти да је капија плава"))
        assertFalse("a reminder", remembers("remember to call mom"))
        assertFalse("inside a message", remembers("send Ana on Viber: remember the milk"))
        assertFalse("after to", remembers("tell Ana to remember the keys"))
        assertFalse("can't", remembers("I can't remember Ana's number"))
        assertFalse("a question", remembers("do you remember what I said"))
        assertFalse("a negation", remembers("don't remember that"))
        assertFalse("forget it", remembers("forget it"))
        assertFalse("remember when", remembers("remember when we met"))
        assertEquals(TaskAllowance.NONE, TaskAllowance.carried(setOf(Category.REMEMBERING)))
    }

    @Test
    fun theSixTasksOfTheDesign() {
        assertEquals(setOf(Category.SENDING), allowed("Send Ana a Viber message that I'm 10 minutes late"))
        assertEquals(emptySet<Category>(), allowed("Turn on hotspot"))
        assertEquals(emptySet<Category>(), allowed("Start Waze navigation to home"))
        assertEquals(emptySet<Category>(), allowed("Open a web page via Firefox and interact with it"))
        assertEquals(setOf(Category.SENDING), allowed("Send yesterday's photos to John on Telegram"))
        assertEquals(emptySet<Category>(), allowed("Read my latest email back to me"))
    }

    @Test
    fun nounsAndWordsOutsideACommandPositionAllowNothing() {
        for (request in listOf(
            "Read my latest message", "What did Ana text me?", "Tell me my next meeting", "Who was my last call?",
            "Answer the quiz", "Text size bigger", "Forward 30 seconds", "Fast forward the song", "Message the group",
        )) {
            assertEquals(request, emptySet<Category>(), allowed(request))
        }
    }

    @Test
    fun aNameCountsWithAMessageAfterItOrWhenMemoryOrTheContactsKnowIt() {
        assertEquals(setOf(Category.SENDING), allowed("Message Ana that I'm late"))
        assertEquals(setOf(Category.SENDING), allowed("Text Marko: running late"))
        assertEquals(setOf(Category.SENDING), allowed("Javi Ani da kasnim"))
        assertEquals(emptySet<Category>(), allowed("Call mom"))
        assertEquals(setOf(Category.CALLS), allowed("Call mom", setOf("Mom")))
        assertEquals(setOf(Category.SENDING), allowed("E-mail Ana Petrović about the plan"))
    }

    @Test
    fun severalVerbsAfterAndThenPleaseOrKestrel() {
        assertEquals(setOf(Category.SENDING, Category.DELETING), allowed("Kestrel, delete the draft and then reply to Ana"))
        assertEquals(setOf(Category.CALLS), allowed("Please dial the office"))
        assertEquals(setOf(Category.DELETING), allowed("Clear history"))
        assertEquals(setOf(Category.SENDING), allowed("Pošalji Ani poruku"))
        assertEquals(setOf(Category.SENDING), allowed("Post a photo of the sunset"))
    }

    @Test
    fun readingTypingAndSettingsAreAlwaysAllowedAndScreenTextOnlyWithSending() {
        val none = TaskAllowance.NONE
        assertTrue(none.allows(Category.READING) && none.allows(Category.TYPING_REQUEST) && none.allows(Category.ORDINARY_SETTINGS))
        assertFalse(none.allows(Category.TYPING_SCREEN_TEXT))
        assertTrue(TaskAllowance(setOf(Category.SENDING)).allows(Category.TYPING_SCREEN_TEXT))
        assertFalse(TaskAllowance(setOf(Category.SENDING, Category.DELETING)).allows(Category.PAYMENTS))
        assertEquals("This task may send messages and delete things after the owner confirms.", TaskAllowance(setOf(Category.SENDING, Category.DELETING)).describe(Mode.STANDARD))
        assertEquals("This task may not send, call or delete anything without asking the owner.", none.describe(Mode.RELAXED))
    }

    // The owner's decision of 17 December 2026: the sentence follows the mode, and in Full-auto a send or a delete runs
    // without asking, also when the task did not ask for it; a call stays the owner's.
    @Test
    fun theAllowancesSentenceFollowsTheMode() {
        val delete = TaskAllowance(setOf(Category.DELETING))

        assertEquals("This task may delete things after the owner confirms.", delete.describe(Mode.STANDARD))
        assertEquals("This task may send messages and delete things without asking the owner.", delete.describe(Mode.FULL_AUTO))
        assertEquals("This task may send messages and delete things without asking the owner.", TaskAllowance.NONE.describe(Mode.FULL_AUTO))
        assertEquals(
            "This task may send messages and delete things without asking the owner. It may open a call for the owner to place himself.",
            TaskAllowance(setOf(Category.CALLS)).describe(Mode.FULL_AUTO),
        )
    }

    // The owner's decision of 17 December 2026: an imperative verb grants its category wherever it stands in the goal.
    @Test
    fun anImperativeVerbGrantsItsCategoryWhereverItStands() {
        assertEquals(setOf(Category.DELETING), allowed("In Simple Gallery, delete the photo of the cat"))
        assertEquals(setOf(Category.SENDING), allowed("Open the note about the trip. Share it with Ana on Telegram."))
        assertEquals(setOf(Category.DELETING), allowed("Go to my expenses and I want you to remove the duplicate ones"))
        assertEquals(setOf(Category.SENDING), allowed("Resend the last message to Ana"))
        assertEquals(setOf(Category.SENDING), allowed("Open Simple SMS Messenger and resend the message that failed"))
        for (request in listOf("What did I delete yesterday?", "Don't delete anything", "Open the photo but never share it", "Which notes can I remove?", "Show my share of the bill")) {
            assertEquals(request, emptySet<Category>(), allowed(request))
        }
    }
}
