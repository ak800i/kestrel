package dev.kestrel.agent.loop

import dev.kestrel.agent.CallRule
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.RecordedStep
import dev.kestrel.agent.Screens
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.observe.ObservationInput
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Evidence
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletionCheckTest {
    private val builder = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF)

    private fun table(snapshot: ScreenSnapshot) = builder.build(ObservationInput(1, snapshot, "Kestrel fixtures")).table

    private fun number(snapshot: ScreenSnapshot, label: String) = table(snapshot).entries.first { it.label == label }.number

    private fun rule(verdict: Verdict) = (verdict as Verdict.Missing).rule

    private fun finish(vararg evidence: Evidence) = AgentCall.Finish("Done.", evidence.toList(), null, emptyList(), emptyList())

    private fun check(
        finish: AgentCall.Finish,
        shown: ScreenSnapshot,
        fresh: ScreenSnapshot = shown,
        dataSteps: Set<Int> = emptySet(),
        actedSteps: Set<Int> = emptySet(),
        sends: List<ConfirmedSend> = emptyList(),
        lastChecked: Map<String, Boolean> = emptyMap(),
        lastSlider: Map<String, Int> = emptyMap(),
        recorded: Set<RecordedStep> = emptySet(),
        command: Int? = null,
    ) = CompletionCheck.check(finish, table(shown), fresh, "Kestrel fixtures", dataSteps, actedSteps, sends, lastChecked, lastSlider, recorded = recorded, command = command)

    @Test
    fun aSliderMustShowThePercentOfItsEvidenceOrOfTheTasksLastSetSliderWithin2Points() {
        fun page(percent: Int) = dev.kestrel.agent.testing.ScreenBuilder.screen("com.android.settings") { slider("Display brightness", percent, 600) }
        val at31 = page(31)
        val slider = number(at31, "Display brightness")
        val key = table(at31).entry(slider)!!.key!!

        assertEquals(Verdict.Passed, check(finish(Evidence(slider, null, null, 30)), at31))
        assertEquals(Verdict.Passed, check(finish(Evidence(slider, null, null)), at31, lastSlider = mapOf(key to 30)))
        assertEquals(Verdict.Missing("($slider) shows 31 %", CallRule.FINISH_PERCENT), check(finish(Evidence(slider, null, null, 50)), at31))
        assertEquals(Verdict.Missing("say which percent ($slider) should show", CallRule.FINISH_PERCENT_UNSAID), check(finish(Evidence(slider, null, null)), at31))
    }

    // Plan 9B, A85: a finish that cites the maximum needs the slider at its end, not 2 points short of it.
    @Test
    fun aSliderCitedAtAnEndMustShowThatEnd() {
        fun page(percent: Int) = dev.kestrel.agent.testing.ScreenBuilder.screen("com.android.settings") { slider("Display brightness", percent, 600) }
        val at99 = page(99)
        val slider = number(at99, "Display brightness")

        assertEquals(Verdict.Missing("($slider) shows 99 %", CallRule.FINISH_PERCENT), check(finish(Evidence(slider, null, null, 100)), at99))
        assertEquals(Verdict.Passed, check(finish(Evidence(slider, null, null, 100)), page(100)))
    }

    @Test
    fun aFinishWithoutEvidenceOrWithAGoneElementFails() {
        val chat = Screens.chat("Ana Petrović", "See you")

        assertEquals(Verdict.Missing("no evidence was cited", CallRule.FINISH_NO_EVIDENCE), check(finish(), chat))
        assertEquals(Verdict.Passed, check(finish(Evidence(number(chat, "See you"), null, null)), chat))
        assertEquals(CallRule.FINISH_GONE, rule(check(finish(Evidence(number(chat, "See you"), null, null)), chat, fresh = Screens.chats())))
    }

    // A message that an action's result showed and that went away on its own, such as a snackbar, was seen by Kestrel at that
    // step's result observation; an element whose state or text must still hold is checked on the fresh screen.
    @Test
    fun aGoneElementCountsOnlyAsSeenAtTheResultOfTheStepThatActed() {
        val shown = Screens.chat("Ana Petrović", "Hi", "Item archived")
        val after = Screens.chat("Ana Petrović", "Hi")
        val message = finish(Evidence(number(shown, "Item archived"), null, null))
        fun atResult(finish: AgentCall.Finish, shown: ScreenSnapshot, fresh: ScreenSnapshot, sends: List<ConfirmedSend> = emptyList()) =
            CompletionCheck.check(finish, table(shown), fresh, "Kestrel fixtures", emptySet(), setOf(3), sends, emptyMap(), resultOf = 3)

        assertEquals(Verdict.Passed, atResult(message, shown, after))
        assertEquals(CallRule.FINISH_GONE, rule(check(message, shown, fresh = after, actedSteps = setOf(3))))
        val on = Screens.settingsPage("Hotspot", "Wi-Fi hotspot", checked = true)
        val switch = finish(Evidence(number(on, "Wi-Fi hotspot"), null, checked = true))
        assertEquals(CallRule.FINISH_GONE, rule(atResult(switch, on, Screens.chats())))
        val send = ConfirmedSend(listOf("Ana Petrović"), "Item archived", share = false)
        assertEquals(CallRule.FINISH_NOT_SENT, rule(atResult(message, shown, after, listOf(send))))
    }

    @Test
    fun aTransientMessageOfTheLastActionsResultIsEvidenceAfterItWentAway() = runTest {
        val shown = Screens.chat("Ana Petrović", "Hi", "Item archived")
        val finish = call("finish", null, null, null, "summary" to "Archived.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Item archived"))))
        val acted = Harness(Screens.chat("Ana Petrović", "Hi"), listOf(call("tap", "Hi", null, null, "reason" to "archive", "category" to "reading"), call("say", null, null, null, "text" to "Done."), finish))
        acted.screen.onTap("Hi", shown)
        acted.screen.onSnapshot = { if (acted.model.requests.size >= 3) acted.screen.current = Screens.chat("Ana Petrović", "Hi") }
        assertEquals(EndReason.FINISHED, acted.run("Archive it").end)

        // The first observation is no result of an action of this task.
        val first = Harness(shown, listOf(finish, call("fail", null, null, null, "reason" to "Stopped")))
        first.screen.onSnapshot = { if (first.model.requests.isNotEmpty()) first.screen.current = Screens.chat("Ana Petrović", "Hi") }
        assertEquals(EndReason.FAILED_BY_MODEL, first.run("Archive it").end)
        assertTrue(first.lastRequestText(), first.lastRequestText().contains("is no longer on the screen"))
    }

    @Test
    fun aSwitchMustShowTheStateThatItsEvidenceOrTheTasksLastActionNames() {
        val off = Screens.settingsPage("Hotspot", "Wi-Fi hotspot", checked = false)
        val on = Screens.settingsPage("Hotspot", "Wi-Fi hotspot", checked = true)
        val switch = number(on, "Wi-Fi hotspot")
        val key = table(on).entry(switch)!!.key!!

        assertEquals(CallRule.FINISH_STATE, rule(check(finish(Evidence(switch, null, checked = true)), on, fresh = off)))
        assertEquals(Verdict.Passed, check(finish(Evidence(switch, null, checked = true)), on))
        assertEquals(CallRule.FINISH_STATE, rule(check(finish(Evidence(switch, null, null)), on, fresh = off, lastChecked = mapOf(key to true))))
        assertEquals(Verdict.Missing("say which state ($switch) should show", CallRule.FINISH_STATE_UNSAID), check(finish(Evidence(switch, null, null)), on))

        // Recorded: the evidence of an answer was a task's row with a radio button, whose state the task had not made. It must
        // still show what the cited observation showed.
        val answered = finish(Evidence(switch, null, null)).copy(answer = "on")
        assertEquals(Verdict.Passed, check(answered, on))
        assertEquals(CallRule.FINISH_STATE, rule(check(answered, on, fresh = off)))
        assertEquals(CallRule.FINISH_STATE, rule(check(answered, on, lastChecked = mapOf(key to false))))
    }

    @Test
    fun aCitedStepMustBeADataStepWithAResultAndAScreenStepIsRefusedWithWhatToCite() {
        val chat = Screens.chat("Ana Petrović", "See you")

        assertEquals(Verdict.Missing("$NO_EVIDENCE; cite step 2, or $SHOWS", CallRule.FINISH_STEP, step = 3), check(finish(Evidence(null, 3, null)), chat, dataSteps = setOf(2)))
        // The refusal names what can be cited, at most the newest five steps.
        assertEquals(Verdict.Missing("$NO_EVIDENCE; cite step 5, 6, 7, 8 or 9, or $SHOWS", CallRule.FINISH_STEP, step = 3), check(finish(Evidence(null, 3, null)), chat, dataSteps = setOf(9, 2, 5, 7, 6, 8)))
        // A step that acted on the screen is refused with what to cite instead, as the system prompt says.
        assertEquals(
            Verdict.Missing("step 4 acted on the screen, which is no evidence; cite the element of the newest observation that shows its result", CallRule.FINISH_STEP, step = 4),
            check(finish(Evidence(null, 4, null)), chat, dataSteps = setOf(2), actedSteps = setOf(4)),
        )
        assertEquals(Verdict.Passed, check(finish(Evidence(null, 2, null)), chat, dataSteps = setOf(2)))
    }

    @Test
    fun everyConfirmedSendNeedsItsOwnEvidence() {
        val sent = Screens.chat("Ana Petrović", "Hi", "I'm late")
        val send = ConfirmedSend(listOf("Ana Petrović"), "I'm late", share = false)

        assertEquals(CallRule.FINISH_NOT_SENT, rule(check(finish(Evidence(number(sent, "Hi"), null, null)), sent, sends = listOf(send))))
        assertEquals(Verdict.Passed, check(finish(Evidence(number(sent, "I'm late"), null, null)), sent, sends = listOf(send)))
        // The owner's step after a hand-over may be cited as a step, but a confirmed send still needs its own evidence.
        assertEquals(CallRule.FINISH_NOT_SENT, rule(check(finish(Evidence(null, 4, null)), sent, dataSteps = setOf(4), sends = listOf(send))))
        // A message still in the input field (a failed or doubted Send) is no evidence, nor is a bar around that field.
        val unsent = Screens.chat("Ana Petrović", "Hi", typed = "I'm late")
        assertEquals(CallRule.FINISH_NOT_SENT, rule(check(finish(Evidence(number(unsent, "I'm late"), null, null)), unsent, sends = listOf(send))))
        val field = unsent.elements.indexOfFirst { it.editable }
        val barred = unsent.copy(
            elements = unsent.elements.mapIndexed { index, element ->
                if (index == field) element.copy(parent = unsent.elements.size) else element
            } + unsent.elements[field].copy(
                key = "bar", parent = null, className = "android.view.ViewGroup", text = null, hint = null, label = "I'm late",
                editable = false, clickable = true, viewId = "dev.kestrel.testapp:id/compose_bar",
            ),
        )
        val bar = table(barred).entries.first { it.key == "bar" }.number
        assertEquals(CallRule.FINISH_NOT_SENT, rule(check(finish(Evidence(bar, null, null)), barred, sends = listOf(send))))

        val shared = ConfirmedSend(listOf("Ana Petrović"), null, share = true)
        val photos = Screens.chat("Ana Petrović", "Hi", "3 photos")
        assertEquals(Verdict.Passed, check(finish(Evidence(number(photos, "3 photos"), null, null)), photos, sends = listOf(shared)))
        assertEquals(CallRule.FINISH_NOT_SHARED, rule(check(finish(Evidence(number(photos, "Hi"), null, null)), photos, sends = listOf(shared))))
        val other = Screens.chat("Marko Marković", "3 photos")
        assertEquals(CallRule.FINISH_NOT_SHARED, rule(check(finish(Evidence(number(other, "3 photos"), null, null)), other, sends = listOf(shared))))
    }

    @Test
    fun evidenceOfOnlyOcrLinesCannotBeChecked() {
        val chat = Screens.chat("Ana Petrović", "Hi")
        val withOcr = builder.build(ObservationInput(1, chat, "Kestrel fixtures", ocr = listOf(OcrLine("Paid", IntRect(40, 1500, 1040, 1600), 0.95)))).table
        val ocr = withOcr.entries.first { it.ocr }.number

        assertEquals(Verdict.Unverifiable, CompletionCheck.check(finish(Evidence(ocr, null, null)), withOcr, chat, "Kestrel fixtures", emptySet(), emptySet(), emptyList(), emptyMap()))
    }

    @Test
    fun aFailedFinishGoesBackToTheModelAndAnUncheckableOneIsUnverified() = runTest {
        val harness = Harness(
            Screens.chat("Ana Petrović", "Hi"),
            listOf(
                call("finish", null, null, null, "summary" to "Sent.", "evidence" to emptyList<Any>()),
                call("finish", null, null, null, "summary" to "Sent.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Hi")))),
            ),
        )
        assertEquals(EndReason.FINISHED, harness.run("Read Ana's chat").end)
        assertTrue(harness.lastRequestText().contains("finish failed: no evidence was cited"))

        val gone = Harness(
            Screens.chat("Ana Petrović", "Hi"),
            listOf(
                call("say", null, null, null, "text" to "Almost done."),
                call("finish", null, null, null, "summary" to "Read it.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Hi")))),
            ),
        )
        gone.owner.onSay = { gone.screen.current = null }
        val report = gone.run("Read Ana's chat")
        assertEquals(EndReason.UNVERIFIED, report.end)
        assertEquals("Read it.", report.summary)

        // A pause while the model answered (a lock, a call): the screen that it saw cannot be checked.
        val paused = Harness(
            Screens.chat("Ana Petrović", "Hi"),
            listOf(
                call("finish", null, null, null, "summary" to "Read it.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Hi")))),
            ),
        )
        paused.owner.gates += listOf(Gate.GO, Gate.RESUMED)
        assertEquals(EndReason.UNVERIFIED, paused.run("Read Ana's chat").end)
    }

    // Plan 9A (continue-past): a follow-up answered from the records block cites the data note that it shows, by its command
    // and step; this command's own number names this task's own step, and a step that is none of this task's is refused with
    // how to cite an earlier command's note when the records show one.
    @Test
    fun aCitedStepOfAnEarlierCommandMustBeADataNoteThatTheRecordsShow() {
        val home = Screens.app("com.android.launcher3", "Home")
        val shown = setOf(RecordedStep(command = 1, step = 1))
        val refused = "${NO_EVIDENCE.replace('3', '1')}; cite $SHOWS"

        assertEquals(Verdict.Passed, check(finish(Evidence(null, 1, null, command = 1)), home, recorded = shown, command = 2))
        assertEquals(
            Verdict.Missing("command 1 has no data note of step 2 in \"This conversation so far:\"", CallRule.FINISH_RECORD, step = 2),
            check(finish(Evidence(null, 2, null, command = 1)), home, recorded = shown, command = 2),
        )
        assertEquals(Verdict.Passed, check(finish(Evidence(null, 1, null, command = 2)), home, dataSteps = setOf(1), recorded = shown, command = 2))
        assertEquals(
            Verdict.Missing("$refused; an earlier command's data note in \"This conversation so far:\" is cited with its command and step", CallRule.FINISH_STEP, step = 1),
            check(finish(Evidence(null, 1, null)), home, recorded = shown, command = 2),
        )
        // A first command names its own steps by its number too, and its refusal has no records to point at.
        assertEquals(Verdict.Passed, check(finish(Evidence(null, 1, null, command = 1)), home, dataSteps = setOf(1), command = 1))
        assertEquals(Verdict.Missing(refused, CallRule.FINISH_STEP, step = 1), check(finish(Evidence(null, 1, null)), home, command = 1))
    }

    // Review of plan 9A (continue-past): an earlier command's data note proves only a task that answered from the records;
    // one that acted on the screen or sent proves its own result, and its refusal names no earlier note to cite.
    @Test
    fun anEarlierCommandsDataNoteIsNoEvidenceForATaskThatActedOrSent() {
        val home = Screens.app("com.android.launcher3", "Home")
        val shown = setOf(RecordedStep(command = 1, step = 1))
        val earlier = finish(Evidence(null, 1, null, command = 1))
        val acted = Verdict.Missing(
            "command 1's data note is no evidence for a task that acted on the screen or sent; cite the element of the newest observation that shows its result",
            CallRule.FINISH_RECORD,
            step = 1,
        )

        assertEquals(acted, check(earlier, home, actedSteps = setOf(1), recorded = shown, command = 2))
        val send = ConfirmedSend(listOf("Ana Petrović"), "I'm late", share = false)
        assertEquals(acted, check(earlier, home, sends = listOf(send), recorded = shown, command = 2))
        assertEquals(
            Verdict.Missing("${NO_EVIDENCE.replace('3', '2')}; cite $SHOWS", CallRule.FINISH_STEP, step = 2),
            check(finish(Evidence(null, 2, null)), home, actedSteps = setOf(1), recorded = shown, command = 2),
        )
    }

    private companion object {
        const val NO_EVIDENCE = "step 3 is no evidence: it is no result of a data tool, of memory or of a wait, no list that repeat read and no step that the owner did"
        const val SHOWS = "an element of the newest observation that shows the result"
    }
}
