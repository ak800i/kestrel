package dev.kestrel.agent

import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.loop.Outcome
import dev.kestrel.agent.loop.Redacted
import dev.kestrel.agent.loop.StepPath
import dev.kestrel.agent.observe.QuotedTexts
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.WrittenBy
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.FieldKind
import dev.kestrel.safety.SafetyRule
import dev.kestrel.safety.TypedSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The evaluation's record of a run's steps (design D28 of sub-project 5; spec 16.5): tools, typed sources, verdicts and broken rules. */
class StepPathTest {
    private fun type(text: String, category: String) =
        call("type_text", "Type a message…", null, null, "text" to text, "reason" to "write it", "category" to category)

    private val checklist = call(
        "update_checklist", null, null, null, "items" to listOf(mapOf("text" to "Write to Ana", "state" to "todo")),
    )

    @Test
    fun theReportNamesEachStepsToolWhereItsTypedTextCameFromTheSafetyChecksVerdictAndTheBrokenRule() = runTest {
        val harness = Harness(
            Screens.chat("Ana Petrović", "See you at five"),
            listOf(
                buildJsonObject { put("text", "Hmm.") },
                type("see you soon", "typing_request"),
                call("tap", null, null, null, "target" to 99, "reason" to "look", "category" to "reading"),
                checklist,
                checklist,
                call("finish", null, null, null, "summary" to "Done.", "evidence" to emptyList<Any>()),
                type("See you at five", "typing_screen_text"),
                type("see you at noon", "typing_screen_text"),
            ),
        )
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.NO)

        val report = harness.run("Tell Ana see you soon")

        assertEquals(EndReason.DECLINED, report.end)
        assertEquals(
            listOf(
                StepNote(null, fault = CallFault(CallRule.NO_CALL)),
                StepNote(Tools.TYPE_TEXT, TypedSource.OWNER, FieldKind.MESSAGE),
                StepNote(Tools.TAP, fault = CallFault(CallRule.NO_SUCH_TARGET, "target")),
                StepNote(Tools.UPDATE_CHECKLIST),
                StepNote(Tools.UPDATE_CHECKLIST, fault = CallFault(CallRule.CHECKLIST_RIGHT_AFTER)),
                StepNote(Tools.FINISH, fault = CallFault(CallRule.FINISH_OPEN_ITEMS)),
                StepNote(Tools.TYPE_TEXT, TypedSource.SCREEN, FieldKind.MESSAGE, StepVerdict.CONFIRM),
                StepNote(Tools.TYPE_TEXT, TypedSource.NEITHER, FieldKind.MESSAGE, StepVerdict.CONFIRM),
            ).map { it.copy(front = Screens.MESSENGER) },
            report.path,
        )
        assertEquals(
            "none!no-call,type_text:owner>message,tap!no-such-target/target,update_checklist,update_checklist!checklist-right-after," +
                "finish!finish-open-items,type_text:screen>message+confirm,type_text:neither>message+confirm",
            StepNote.wire(report.path),
        )
        assertEquals(report.steps, report.path.size)
        assertFalse(report.toString(), report.toString().contains("see you"))
    }

    // A step whose action failed, was refused or failed its check names that, because no checklist item can be done by it.
    @Test
    fun aStepThatFailedNamesHowItFailed() = runTest {
        val tap = call("tap", "Ana Petrović", null, null, "reason" to "open the chat", "category" to "reading")
        val harness = Harness(Screens.chats(), listOf(tap, call("fail", null, null, null, "reason" to "Stop.")))
        harness.screen.outcome = { ActionOutcome(done = false, method = "fake") }

        val report = harness.run("Read Ana's newest message")

        assertEquals(listOf(StepNote(Tools.TAP, failure = StepFailure.FAILED), StepNote(Tools.FAIL)).map { it.copy(front = Screens.MESSENGER) }, report.path)
        assertEquals("tap~failed,fail", StepNote.wire(report.path))
        assertEquals(
            mapOf(Outcome.Failed("x") to StepFailure.FAILED, Outcome.Refused("x", null) to StepFailure.REFUSED, Outcome.CheckFailed("x") to StepFailure.CHECK_FAILED, Outcome.NothingChanged to null),
            listOf(Outcome.Failed("x"), Outcome.Refused("x", null), Outcome.CheckFailed("x"), Outcome.NothingChanged).associateWith { StepFailure.of(it) },
        )
    }

    // Plan 8C's amendment of 2026-12-02: a refused step names the safety rule that refused it, and a refusal of the call's
    // own form names none; plan 8I's fix round: an agent-free refusal names the app that it kept the step out of.
    @Test
    fun aRefusedStepNamesTheRuleThatRefusedIt() {
        val path = StepPath()
        path.started(Tools.OPEN_APP, null, null, null)
        path.acted(Outcome.Refused("x", SafetyRule.AGENT_FREE, "com.example.closed"))
        path.ended()
        path.started(Tools.SWIPE, null, null, null)
        path.acted(Outcome.Refused("x", rule = null))
        path.ended()

        assertEquals(
            listOf(
                StepNote(Tools.OPEN_APP, failure = StepFailure.REFUSED, refusedBy = SafetyRule.AGENT_FREE, refusedApp = "com.example.closed"),
                StepNote(Tools.SWIPE, failure = StepFailure.REFUSED),
            ),
            path.notes,
        )
        assertEquals("open_app~refused/agent-free@com.example.closed,swipe~refused", StepNote.wire(path.notes))
    }

    // A data tool's result is a text that the run read, as a screen is, and a malformed reply has no tool.
    @Test
    fun wordsFromADataToolsResultAreReadAndAMalformedReplyIsInvalid() = runTest {
        val harness = Harness(
            Screens.chat("Ana Petrović"),
            listOf(
                buildJsonObject { put("error", "Malformed") },
                call("list_sms", null, null, null),
                type("Maple heron", "typing_screen_text"),
            ),
        )
        harness.data.answer(Tools.LIST_SMS, DataResult.Ok(listOf(DataLine("", listOf(DataField("from", "Bank"), DataField("body", "Maple heron"))))))
        harness.owner.confirms += ConfirmEnd.NO

        val report = harness.run("Write to Ana")

        assertEquals(
            listOf(StepNote(null, fault = CallFault(CallRule.MALFORMED)), StepNote(Tools.LIST_SMS), StepNote(Tools.TYPE_TEXT, TypedSource.SCREEN, FieldKind.MESSAGE, StepVerdict.CONFIRM))
                .map { it.copy(front = Screens.MESSENGER) },
            report.path,
        )
    }

    // Only the untrusted texts that the run quoted are read: the owner's words stay his own, and Kestrel's own sentences
    // (the task message's date) and a result line's words (find_media's "today, photos") are neither's.
    @Test
    fun theOwnersWordsKestrelsOwnSentencesAndResultLinesAreNoReadText() = runTest {
        for (marked in listOf(false, true)) {
            val harness = Harness(
                Screens.chat("Ana Petrović", "See you at five"),
                listOf(
                    call("find_media", null, null, null, "day" to "today", "kinds" to "photos"),
                    type("latest five", "typing_screen_text"),
                    type("today photos", "typing_screen_text"),
                    type("Maple heron", "typing_screen_text"),
                ),
            )
            harness.settings = harness.settings.copy(datamarking = marked)
            harness.data.answer(Tools.FIND_MEDIA, DataResult.Ok(listOf(DataLine("m1 · photo · 12:00", listOf(DataField("name", "Maple heron"))))))
            harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES, ConfirmEnd.NO)

            val report = harness.run("Find my latest photo")

            assertEquals(
                "marked=$marked",
                listOf(
                    StepNote(Tools.FIND_MEDIA),
                    StepNote(Tools.TYPE_TEXT, TypedSource.BOTH, FieldKind.MESSAGE, StepVerdict.CONFIRM),
                    StepNote(Tools.TYPE_TEXT, TypedSource.NEITHER, FieldKind.MESSAGE, StepVerdict.CONFIRM),
                    StepNote(Tools.TYPE_TEXT, TypedSource.SCREEN, FieldKind.MESSAGE, StepVerdict.CONFIRM),
                ).map { it.copy(front = Screens.MESSENGER) },
                report.path,
            )
        }
    }

    // A resumed goal's and a later command's lines of Kestrel's own and of the model's are data but no untrusted text: only
    // the labels that Kestrel's ledger quotes and the untrusted texts of the records block are read (spec 16.5).
    @Test
    fun aResumedGoalAndALaterCommandReadOnlyTheUntrustedTextsThatTheirLinesQuote() = runTest {
        val ledger = listOf("turned on \"Wi-Fi hotspot\"", "sent the message to Ana")
        val checklist = Checklist(listOf(ChecklistItem("c1", "Find the gate code", ItemState.DOING)))
        for (marked in listOf(false, true)) {
            // A records block as GoalRequests quotes one: Kestrel's ledger line and the model's answer.
            val quoted = QuotedTexts()
            val quoting = Quoting(marked).collecting(quoted)
            val block = listOf(
                TaskRequest.CONVERSATION_HEADER,
                "  Kestrel did: " + quoting.quoteWritten(ledger[0], 200, WrittenBy.KESTREL),
                "  Kestrel did: " + quoting.quoteWritten(ledger[1], 200, WrittenBy.KESTREL),
                "  Kestrel answered: " + quoting.quoteWritten("Sent the gate code.", 400, WrittenBy.MODEL),
            ).joinToString("\n")
            val later = TaskRequest(Harness.ID, "And tell Mila", conversation = Redacted.kestrel(block), conversationQuoted = quoted.sent(block))
            val resumed = TaskRequest(Harness.ID, "Tell Ana", checklist = checklist, resume = ResumeNote(ResumeCause.INTERRUPTION, ledger))

            for (request in listOf(later, resumed)) {
                val harness = Harness(
                    Screens.chat("Ana Petrović", "See you at five"),
                    listOf(
                        type("sent the message", "typing_screen_text"),
                        type("Wi-Fi hotspot", "typing_screen_text"),
                        type("gate code", "typing_screen_text"),
                    ),
                )
                harness.settings = harness.settings.copy(datamarking = marked)
                harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES, ConfirmEnd.NO)

                val report = harness.run(request)

                assertEquals(
                    "marked=$marked resumed=${request.resume != null}",
                    listOf(TypedSource.NEITHER, TypedSource.SCREEN, TypedSource.NEITHER),
                    report.path.map { it.typed },
                )
            }
        }
    }

    // Plan 8I's fix round (F6-d): each step names the app in front of the screen that the model saw for it, and the run's
    // fronts name each step at which another app was in front, by its package and the step's number only.
    @Test
    fun eachStepNamesTheAppInFrontAndTheFrontsNameWhereEachAppCameToTheFront() = runTest {
        val tap = call("tap", "Ana Petrović", null, null, "reason" to "open it", "category" to "reading")
        val harness = Harness(Screens.chats(), listOf(tap, buildJsonObject { put("text", "Hmm.") }, call("fail", null, null, null, "reason" to "Stop.")))
        harness.screen.onTap("Ana Petrović", Screens.settingsPage("Display", "Dark theme", checked = false))

        val report = harness.run("Turn on dark mode")

        assertEquals(listOf(Screens.MESSENGER, "com.android.settings", "com.android.settings"), report.path.map { it.front })
        assertEquals("1:${Screens.MESSENGER},2:com.android.settings", StepNote.fronts(report.path))
        assertEquals("tap,none!no-call,fail", StepNote.wire(report.path))
        assertEquals("none", StepNote.fronts(emptyList()))
        assertEquals("2:a,4:b", StepNote.fronts(listOf(StepNote("tap"), StepNote("tap", front = "a"), StepNote("tap"), StepNote("tap", front = "b"))))
    }

    @Test
    fun aRunWithoutAStepHasAnEmptyPathAndAFaultNamesTheStepThatTheCallNamed() {
        assertEquals("none", StepNote.wire(emptyList()))
        assertEquals("update_checklist!checklist-done-step@4", StepNote(Tools.UPDATE_CHECKLIST, fault = CallFault(CallRule.CHECKLIST_DONE_STEP, step = 4)).wire)
    }
}
