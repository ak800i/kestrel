package dev.kestrel.agent.loop

import dev.kestrel.agent.CallRule
import dev.kestrel.agent.RecordedStep
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.RuleStatements
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTitle
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.SliderPercent

/**
 * The result of [CompletionCheck.check]: passed; what was missing, which the model gets as "finish failed: …", with the
 * rule that the finish broke; or
 * evidence that Kestrel cannot check (only OCR lines), which ends the task as unverified (D21).
 */
sealed interface Verdict {
    data object Passed : Verdict

    data object Unverifiable : Verdict

    /** [step] is the step that the evidence named when the rule refused that step. */
    data class Missing(val what: String, val rule: CallRule, val step: Int? = null) : Verdict {
        override fun toString(): String = "Missing(length=${what.length}, rule=$rule, step=$step)"
    }
}

/**
 * Spec 11.8's completion check (design D21; r61): `finish` must cite evidence, and Kestrel checks it on a fresh snapshot
 * taken after the settle wait. A cited element of the newest observation ([table]) must still exist with the same key and
 * label, or an element with the same label and class in the same app, unless [table] is the result observation of the step
 * [resultOf], the step that acted last, whose result Kestrel recorded: an element of it that shows no state, value or typed
 * text, such as a snackbar that went away on its own, counts as seen there; a cited checkable element must show the state that
 * its evidence names, or else the state that the task's own last action on it produced ([lastChecked]), or else, for a
 * `finish` that gives an exact answer, whose evidence is what the screen shows and no state that the task made, the state
 * that the cited observation showed; one of the three must exist; a cited step must be one of [steps] ([Done.evidence]): the task's data steps whose result was `ok`, what Kestrel's own code did and confirmed, such as a change of the memory, its list reads (plan 9B's
 * fix round 4: the pages that `repeat` read are what Kestrel read, as a data tool's result is) and the steps that the
 * owner did by hand after a hand-over, or of an earlier command whose data note the records block shows in full
 * ([recorded]), by that command's number (plan 9A, continue-past): a follow-up that answers from the records proves it
 * there, as its data tool's step would, and the evidence's command of this command itself ([command]) names this task's
 * own step. Only a task that answered from the records, with no step that acted on the screen and no send of its own, may
 * cite an earlier command's note, and only then does the refusal of a step that is none of this task's say how to cite one.
 * A step of [actedSteps], which acted on the screen, is no evidence, because a fresh
 * screen cannot show what a past action did, and its refusal tells the model to cite the element that shows the result; the
 * refusal of any other step names the steps that it can cite.
 * OCR lines cannot be checked; evidence made only of them is [Verdict.Unverifiable]. Every confirmed send needs its own
 * evidence, also after a hand-over: a cited element that holds the sent text outside an input field, or after a share, a
 * screen whose title is the confirmed recipient with a cited element of the shared items (review B M14).
 */
internal object CompletionCheck {
    fun check(
        finish: AgentCall.Finish,
        table: ObservationTable,
        fresh: ScreenSnapshot,
        appLabel: String?,
        steps: Set<Int>,
        actedSteps: Set<Int>,
        sends: List<ConfirmedSend>,
        lastChecked: Map<String, Boolean>,
        lastSlider: Map<String, Int> = emptyMap(),
        hide: (String) -> String = { it },
        recorded: Set<RecordedStep> = emptySet(),
        command: Int? = null,
        resultOf: Int? = null,
    ): Verdict {
        if (finish.evidence.isEmpty()) return Verdict.Missing("no evidence was cited", CallRule.FINISH_NO_EVIDENCE)
        val cited = mutableListOf<String>()
        // The fresh elements that the evidence cites, by index.
        val shown = mutableListOf<Int>()
        var media = false
        var checkable = false
        // A task that neither acted on the screen nor sent answered from the records, which only then prove its answer.
        val fromRecords = actedSteps.isEmpty() && sends.isEmpty()
        for (evidence in finish.evidence) {
            val step = evidence.step
            val target = evidence.target
            // This command's own number names this task's own step.
            val earlier = evidence.command?.takeIf { it != command }
            if (step != null && earlier != null) {
                if (!fromRecords) return Verdict.Missing("command $earlier's data note is no evidence for a task that acted on the screen or sent; $SHOWN_RESULT", CallRule.FINISH_RECORD, step)
                if (RecordedStep(earlier, step) !in recorded) {
                    return Verdict.Missing("command $earlier has no data note of step $step in \"${TaskRequest.CONVERSATION_HEADER}\"", CallRule.FINISH_RECORD, step)
                }
                checkable = true
            } else if (step != null) {
                if (step in actedSteps) return Verdict.Missing("step $step acted on the screen, which is no evidence; $SHOWN_RESULT", CallRule.FINISH_STEP, step)
                if (step !in steps) {
                    val again = if (fromRecords && recorded.isNotEmpty()) "; ${RuleStatements.CITE_EARLIER}" else ""
                    return Verdict.Missing("step $step is no evidence: it is $NO_EVIDENCE; cite ${citable(steps)}$again", CallRule.FINISH_STEP, step)
                }
                checkable = true
            }
            if (target == null) continue
            val entry = table.entry(target) ?: return Verdict.Missing("($target) is not in the newest observation", CallRule.FINISH_UNOBSERVED)
            val key = entry.key
            if (entry.ocr || key == null) continue
            checkable = true
            val element = fresh.element(key)?.takeIf { it.label == entry.label && it.className == entry.className }
                ?: fresh.elements.firstOrNull { it.label == entry.label && it.className == entry.className && it.packageName == entry.packageName }
            if (element == null) {
                // What the acting step's own result showed, such as a snackbar, may go away on its own; Kestrel saw it there.
                // An element whose state, value or text must still hold is checked on the fresh screen alone.
                if (resultOf == null || entry.checkable || entry.slider || entry.editable) return Verdict.Missing("($target) is no longer on the screen", CallRule.FINISH_GONE)
                continue
            }
            if (element.checkable) {
                val wanted = evidence.checked ?: lastChecked[key] ?: entry.checked.takeIf { finish.answer != null } ?: return Verdict.Missing("say which state ($target) should show", CallRule.FINISH_STATE_UNSAID)
                if (element.checked != wanted) return Verdict.Missing("($target) is ${if (element.checked) "checked" else "not checked"}", CallRule.FINISH_STATE)
            }
            // A cited slider shows the percent of its evidence or of the task's last set_slider (design D19 of sub-project 6).
            val shownPercent = element.sliderPercent
            if (element.slider && shownPercent != null) {
                val wantedPercent = evidence.percent ?: lastSlider[key] ?: return Verdict.Missing("say which percent ($target) should show", CallRule.FINISH_PERCENT_UNSAID)
                if (!SliderPercent.holds(shownPercent, wantedPercent)) return Verdict.Missing("($target) shows $shownPercent %", CallRule.FINISH_PERCENT)
            }
            val text = listOfNotNull(element.label, element.text, element.contentDescription).joinToString(" ")
            cited += text
            fresh.elements.indexOf(element).takeIf { it >= 0 }?.let(shown::add)
            media = media || MEDIA_CLASSES.any { element.className?.endsWith(it) == true } || Normalizer.words(text).any { it in MEDIA_WORDS }
        }
        if (!checkable) return Verdict.Unverifiable
        val front = ScreenTree.frontWindow(fresh)
        val title = front?.let { ScreenTitle.of(fresh, it, appLabel, withRule3 = false) }
        for (send in sends) {
            val shown = if (send.share || send.content.isNullOrBlank()) {
                title != null && send.recipients.any { Normalizer.normalize(it) == Normalizer.normalize(title) } && (media || (!send.share && cited.isNotEmpty()))
            } else {
                val content = Normalizer.normalize(send.content)
                shown.any { holdsSent(fresh, it, content, hide) }
            }
            if (!shown) {
                return if (send.share) {
                    Verdict.Missing("the chat it was shared to, with the shared items, is not on the screen", CallRule.FINISH_NOT_SHARED)
                } else {
                    Verdict.Missing("no cited element shows the sent message", CallRule.FINISH_NOT_SENT)
                }
            }
        }
        return Verdict.Passed
    }

    /**
     * Whether the element at [index] shows the sent [content] (folded): a text that is still in an input field is not sent
     * (a failed or doubted Send leaves it there), so an editable element is no evidence, and a container counts only
     * by the text that remains when its editable descendants' texts are taken out of its label (D21). The confirmation
     * named a vault value that the task typed by its kind ("your IBAN"), so the element's text is compared in the same
     * form, with each such value replaced by [hide], never the other way round.
     */
    private fun holdsSent(screen: ScreenSnapshot, index: Int, content: String, hide: (String) -> String): Boolean {
        val element = screen.elements[index]
        if (element.editable) return false
        val fields = screen.elements.indices
            .filter { screen.elements[it].editable && index in ScreenTree.ancestors(screen, it) }
            .flatMap { listOfNotNull(screen.elements[it].text, screen.elements[it].label) }
            .filter { it.isNotBlank() }
        val label = fields.fold(element.label.orEmpty()) { rest, field -> rest.replace(field, " ") }
        val own = listOfNotNull(element.text?.takeIf { fields.isEmpty() }, element.contentDescription, label).joinToString(" ")
        return Normalizer.normalize(hide(own)).contains(content)
    }

    // What a finish can cite in place of a step that is no evidence: the newest of [steps], and always the screen.
    private fun citable(steps: Set<Int>): String {
        val newest = steps.sorted().takeLast(STEPS_NAMED).map(Int::toString)
        val named = if (newest.size < 2) newest.joinToString("") else "${newest.dropLast(1).joinToString(", ")} or ${newest.last()}"
        return if (named.isEmpty()) SHOWS else "step $named, or $SHOWS"
    }

    private const val STEPS_NAMED = 5
    private const val NO_EVIDENCE = "no result of a data tool, of memory or of a wait, no list that repeat read and no step that the owner did"
    private const val SHOWS = "an element of the newest observation that shows the result"
    private const val SHOWN_RESULT = "cite the element of the newest observation that shows its result"

    private val MEDIA_CLASSES = listOf("ImageView", "VideoView")
    private val MEDIA_WORDS = setOf(
        "photo", "photos", "video", "videos", "image", "images", "picture", "pictures",
        "fotografija", "fotografije", "slika", "slike", "snimak", "snimci",
    )
}
