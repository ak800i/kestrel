package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.TableEntry
import dev.kestrel.agent.observe.TreeQuality
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.Badge
import dev.kestrel.agent.port.Capture
import dev.kestrel.agent.port.CaptureTarget
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Tools
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.providers.chat.Part
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSignature
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.Signature

/**
 * `look_closer`'s steps (design D20; spec 11.6), one per call on the same area of the same screen, the whole screen or one
 * element (plan 9C, B20: a look at one control must not use up the whole screen's OCR): OCR where the tree has no text,
 * then a screenshot for the model after the owner's yes, and at every later call a fresh screenshot, because the picture
 * can change while the tree stays the same, as a playing video or a slide does (plan 9B's fix round 1); the numbers for
 * the owner to pick from come only when no screenshot can be taken. A call with a
 * target limits OCR and the screenshot to that element. When a step cannot run here (no OCR files, a model without
 * images, the owner's no or no answer), the next one runs in the same call. Both questions go through the run's
 * [OwnerTalk], so an interrupted one is asked again. Captures stay in memory and are closed at once.
 */
internal class LookCloser(private val run: TaskRun) {
    // The steps taken on each screen, by its signature, and area, the target's bounds or null for the whole screen.
    private val calls = mutableMapOf<Pair<Signature, IntRect?>, Int>()
    private var ocrMissing = false

    // How far look_closer read each cut text, by the element's key: the text that it read and where its next page starts.
    private class Reading(val text: String, val next: Int)

    private val readings = mutableMapOf<String, Reading>()

    /**
     * The text step (plan 9B, A78): on a target whose line cut its text ([TableEntry.fullText]), the text that the tree holds,
     * redacted, in pages of [PAGE] characters, before any OCR or picture; each page reads new characters, so it is progress, as a
     * list read's page is. A page of a text of lines ends at the end of its last whole line, and the next page begins with the
     * next line, so that no line, such as a record of a table, is split (plan 9B, A79); a page that holds no line break goes on
     * where the last page ended, [OVERLAP] characters back, so that the model can join the pages. A text that changed since
     * starts again at its first character, and says so. Null when the target's line cut nothing, or its text was read to its end.
     */
    private suspend fun text(call: AgentCall.LookCloser, target: TableEntry): Done? {
        val whole = target.fullText ?: return null
        val key = target.key ?: return null
        val before = readings[key]
        val changed = before != null && before.text != whole
        val from = if (before == null || changed) 0 else before.next
        if (from >= whole.length) return null
        val limit = safe(whole, minOf(whole.length, from + PAGE))
        val lineEnd = whole.lastIndexOf('\n', limit - 1).takeIf { limit < whole.length && it >= from }
        val end = lineEnd?.plus(1) ?: limit
        // Only a page before the last goes on before its end, so that the model can join the pages; the last page ends the text.
        val following = when {
            end >= whole.length -> whole.length
            lineEnd != null -> end
            else -> safe(whole, end - OVERLAP)
        }
        readings[key] = Reading(whole, following)
        val again = if (changed) " The text changed since the last read, so this starts again at its first character." else ""
        val next = if (end >= whole.length) "This is the end of the text." else "look_closer on [${target.number}] again reads on from character ${following + 1}."
        val line = "look_closer read characters ${from + 1}–$end of ${whole.length} of [${target.number}]'s text.$again $next\n" +
            run.quoting.quoteWhole(whole.substring(from, end))
        run.auditNote(Tools.LOOK_CLOSER, line)
        return Done(
            call.tool, target = target, result = line, after = run.fresh(), read = true, progress = true,
            summary = "Step ${run.replies}: look_closer read characters ${from + 1} to $end of a text.",
            last = "look_closer read characters ${from + 1}–$end of a text",
        )
    }

    // [index] moved back off the second half of a surrogate pair, so that a page never splits a character.
    private fun safe(text: String, index: Int): Int = if (index in 1 until text.length && text[index].isLowSurrogate()) index - 1 else index

    /** Why a capture gave no picture: a secure window, or Kestrel's fixed sentence of `Capture.NotNow`. */
    private class NoCapture(val secure: Boolean, val reason: String) : Exception(null, null, false, false)

    suspend fun step(call: AgentCall.LookCloser): Done {
        val target = call.target?.let(run.observation.table::entry)
        target?.let { text(call, it) }?.let { return it }
        val area = run.observation.signature to target?.bounds
        val count = calls.getOrDefault(area, 0)
        calls[area] = count + 1
        return try {
            when (count) {
                0 -> ocr(call, target) ?: screenshot(call, target) ?: numbers(call)
                else -> screenshot(call, target) ?: numbers(call)
            }
        } catch (e: NoCapture) {
            // A secure screen goes on with the numbers next time; anything else may be tried again.
            calls[area] = if (e.secure) 2 else count
            Done(
                call.tool, result = e.reason, summary = "Step ${run.replies}: look_closer could not capture the screen.",
                last = "look_closer could not capture the screen", after = run.fresh(), progress = false,
            )
        }
    }

    // Step 1 (D20; r61): OCR on the regions without tree text, never on password or data-sensitive elements. The
    // observation shows the kept lines ([sorted]), and its redaction pass reads every line that OCR read, so that a kept
    // part of a secret that a dropped line holds the rest of is redacted too (spec 12.6). Null: no OCR files.
    private suspend fun ocr(call: AgentCall.LookCloser, target: TableEntry?): Done? {
        val snapshot = run.fresh()
        if (!run.frontCheck.capturable(snapshot)) return null
        val window = CaptureTarget.of(snapshot) ?: return null
        val lines = withCapture(window) { capture -> read(capture, snapshot, target) } ?: return null
        val sorted = sorted(lines, snapshot)
        val kept = sorted.kept
        return Done(
            call.tool, target = target, after = snapshot, ocr = kept, maskedOcr = sorted.masked, ocrCopies = sorted.copies, progress = kept.isNotEmpty(),
            result = "look_closer read ${kept.size} lines of text.",
            summary = "Step ${run.replies}: look_closer read ${kept.size} lines.",
            last = "look_closer read ${kept.size} lines",
        )
    }

    /** A picture for the vision parse, its OCR lines (null when the phone has no OCR) and its place on the screen (plan 9B, Task 10). */
    class ParseShot(val image: Part.Image, val ocr: List<OcrLine>?, val area: IntRect)

    /**
     * A screenshot of [now] for the vision parse (plan 9B, Task 10), prepared as step 2 prepares one, with the OCR lines of
     * the regions that the tree does not read, only where Kestrel may take it without asking ([FrontCheck.approvedTarget]).
     */
    suspend fun parseShot(model: RoleModel, now: ScreenSnapshot): ParseShot? {
        if (!model.takesImages) return null
        val window = run.frontCheck.approvedTarget(now) ?: return null
        return try {
            withCapture(window) { capture ->
                val capturedAt = run.ports.clock.elapsedMillis()
                // OCR reads the whole window that the parse reads, so that their texts can agree (plan 9B's fix round 2).
                val bounds = ScreenTree.frontWindow(now)?.bounds ?: return@withCapture null
                val lines = run.ports.eyes.read(capture, listOf(bounds), secrets(now))
                val masks = masks(now, lines.orEmpty())
                // As for step 2's picture: a secret that moved after the capture would show beside its black box.
                if (!masksHold(capturedAt, masks, lines.orEmpty())) return@withCapture null
                val area = IntRect(capture.originX, capture.originY, capture.originX + capture.image.width, capture.originY + capture.image.height)
                ParseShot(run.ports.eyes.encode(capture, masks, emptyList()), lines, area)
            }
        } catch (e: NoCapture) {
            null
        }
    }

    /**
     * A screenshot of the newest screen for the completion audit (plan 9B, Task 11), prepared as step 2 prepares one, only
     * where Kestrel may take it without asking: [model] takes images, and [FrontCheck.approvedTarget] names the screen's
     * window. Null otherwise, or when the capture fails.
     */
    suspend fun approvedShot(model: RoleModel): Part.Image? {
        if (!model.takesImages) return null
        val now = run.fresh()
        val window = run.frontCheck.approvedTarget(now) ?: return null
        return try {
            (withCapture(window) { capture -> shot(capture, now, null) } as? Shot.Sent)?.image
        } catch (e: NoCapture) {
            null
        }
    }

    // Step 2 (D20): a screenshot for a model that takes images, after the owner's yes, with every secret masked. The
    // observation with step 1's OCR lines stays the newest, because the picture's numbers are its numbers.
    private suspend fun screenshot(call: AgentCall.LookCloser, target: TableEntry?): Done? {
        val asked = run.fresh()
        val front = ScreenTree.frontWindow(asked)?.packageName ?: return null
        if (!run.currentModel.takesImages || !run.frontCheck.capturable(asked)) return null
        val provider = run.ports.model.model
        if (!run.recalled(false) { run.ports.screenshots.approved(front, provider.providerId) }) {
            val app = run.label(front) ?: front.substringAfterLast('.')
            val warning = if (ocrMissing) " I can't hide numbers that only the picture shows." else ""
            val answer = run.talk.ask("May I send a screenshot of $app to ${provider.providerName}?$warning", AnswerKind.SCREENSHOT)
            when (approval(answer)) {
                Approval.ALWAYS -> run.remembering { run.ports.screenshots.approve(front, provider.providerId) }
                Approval.ONCE -> Unit
                Approval.NO -> return null
            }
        }
        // The owner may take a while to answer: a screen that changed since the question is never captured (spec 12.5).
        run.gate()
        repeat(CAPTURES) {
            val now = run.fresh()
            val same = ScreenTree.frontWindow(now)?.packageName == front && ScreenSignature.of(now).sameScreen(ScreenSignature.of(asked))
            val window = CaptureTarget.of(now)
            if (!same || window == null || !run.frontCheck.capturable(now)) {
                return Done(
                    call.tool, result = CHANGED, summary = "Step ${run.replies}: look_closer took no screenshot; the screen changed.",
                    last = "look_closer took no screenshot; the screen changed", after = now, progress = false,
                )
            }
            val shot = withCapture(window) { capture -> shot(capture, now, target) } ?: return Done(call.tool, Outcome.Failed(NO_SCREENSHOT), target)
            val image = (shot as? Shot.Sent)?.image ?: return@repeat
            return Done(
                call.tool, target = target, screenshot = image, progress = false,
                result = "the screenshot follows.",
                summary = "Step ${run.replies}: look_closer sent a screenshot.",
                last = "look_closer sent a screenshot",
            )
        }
        return Done(
            call.tool, result = MOVED, summary = "Step ${run.replies}: look_closer took no screenshot; the screen moved.",
            last = "look_closer took no screenshot; the screen moved", after = run.fresh(), progress = false,
        )
    }

    private sealed interface Shot {
        class Sent(val image: Part.Image) : Shot

        data object Moved : Shot
    }

    // The masks come from [now], read before the capture. With a target, the picture holds only the target (D20), where
    // OCR read every line for the masks.
    private suspend fun shot(capture: Capture.Captured, now: ScreenSnapshot, target: TableEntry?): Shot? {
        val capturedAt = run.ports.clock.elapsedMillis()
        val captured = IntRect(capture.originX, capture.originY, capture.originX + capture.image.width, capture.originY + capture.image.height)
        val area = target?.let { it.bounds.intersect(captured) ?: return null }
        val lines = read(capture, now, target).orEmpty()
        val masks = masks(now, lines)
        if (!masksHold(capturedAt, masks, lines)) return Shot.Moved
        return Shot.Sent(run.ports.eyes.encode(capture, masks, badges(), area))
    }

    // Whether the parts that [masks] black out are still where they were, by the tree after the capture
    // ([FrontCheck.afterCapture]): when they are elsewhere, such as a chat row that a new message pushed up, the picture
    // may show a secret beside its black box (review 5C-A M2). A tree that cannot be read counts as moved.
    private suspend fun masksHold(capturedAt: Long, masks: List<IntRect>, lines: List<OcrLine>): Boolean {
        val after = run.frontCheck.afterCapture(capturedAt) ?: return false
        return masks(after, lines).toSet() == masks.toSet()
    }

    // Step 3 (D20): the owner picks a number on the screen; at most four numbers are also the card's buttons (plan 7F).
    private suspend fun numbers(call: AgentCall.LookCloser): Done {
        run.ports.screen.showBadges(badges())
        try {
            val answer = run.talk.ask(WHICH, AnswerKind.PICK_NUMBER, choices(), highest())
            val picked = (answer as? Answer.Number)?.n?.takeIf { run.observation.table.entry(it) != null }
                ?: return Done(call.tool, Outcome.NoAnswer)
            return Done(call.tool, Outcome.Answered, extra = Redacted.kestrel("The owner picked [$picked]."))
        } finally {
            run.ports.screen.hideBadges()
        }
    }

    private suspend fun <T> withCapture(window: CaptureTarget, block: suspend (Capture.Captured) -> T?): T? =
        when (val capture = run.frontCheck.capture(window)) {
            is Capture.Captured -> capture.image.use { block(capture) }
            Capture.Secure -> throw NoCapture(secure = true, reason = SECURE)
            is Capture.NotNow -> throw NoCapture(secure = false, reason = capture.reason)
        }

    private suspend fun read(capture: Capture.Captured, snapshot: ScreenSnapshot, target: TableEntry?): List<OcrLine>? {
        val window = ScreenTree.frontWindow(snapshot) ?: return emptyList()
        val regions = if (target != null) listOf(target.bounds) else TreeQuality.textless(snapshot, window.id, window.bounds)
        val lines = run.ports.eyes.read(capture, regions, secrets(snapshot))
        if (lines == null) ocrMissing = true
        return lines
    }

    // Password fields and data-sensitive elements, which OCR never reads.
    private fun secrets(snapshot: ScreenSnapshot): List<IntRect> = snapshot.elements.filter { it.password || it.dataSensitive }.map { it.bounds }

    // A line whose centre lies in an element with text, or that covers more than half of its area with it, is dropped.
    private fun overlapsText(line: OcrLine, snapshot: ScreenSnapshot): Boolean = snapshot.elements.any { element ->
        if (element.label.isNullOrBlank()) return@any false
        val overlap = element.bounds.intersect(line.bounds) ?: return@any false
        val centre = IntRect(line.bounds.centerX, line.bounds.centerY, line.bounds.centerX + 1, line.bounds.centerY + 1)
        element.bounds.contains(centre) || overlap.width.toLong() * overlap.height * 2 > line.bounds.width.toLong() * line.bounds.height
    }

    // Password fields, data-sensitive elements, and every element and OCR box whose text the redactor's one pass over the
    // screen changed (merged rows, the lines that the cap left out, and the OCR boxes that the observation leaves out,
    // whatever their score, included): the masks read the same texts in the same reading order as the observation (D20;
    // review B I12, B2-M8; spec 12.6).
    private suspend fun masks(snapshot: ScreenSnapshot, lines: List<OcrLine>): List<IntRect> {
        val secret = snapshot.elements.filter { it.password || it.dataSensitive }.map { it.bounds }
        val sorted = sorted(lines, snapshot)
        return secret + run.table(snapshot, sorted.kept, sorted.masked, sorted.copies).redactedBounds
    }

    /**
     * The OCR [lines] of [snapshot], sorted once for the observation and for the masks: the [kept] lines that the
     * observation shows (no overlap with tree text, a mean score of at least 0.8, each given once by the eyes), the
     * [masked] lines that only the masks cover, and the [copies] that the eyes left out because a kept line holds them.
     */
    private class OcrSort(val kept: List<OcrLine>, val masked: List<OcrLine>, val copies: List<OcrLine>)

    private fun sorted(lines: List<OcrLine>, snapshot: ScreenSnapshot): OcrSort {
        val readable = lines.filter { it.score >= MIN_SCORE && !overlapsText(it, snapshot) }
        val kept = run.ports.eyes.once(readable)
        return OcrSort(kept, lines - readable.toSet(), readable - kept.toSet())
    }

    private enum class Approval { ALWAYS, ONCE, NO }

    // D20: only "always" and "always for this app" approve for good, and only the yes words send once; an answer with a
    // word of refusal is a no ("No, always ask me first.").
    private fun approval(answer: Answer): Approval {
        val text = when (answer) {
            is Answer.Text -> Normalizer.normalize(answer.text)
            Answer.Yes -> "yes"
            else -> return Approval.NO
        }
        return when {
            Normalizer.words(text).any { it in REFUSALS } -> Approval.NO
            text in ALWAYS -> Approval.ALWAYS
            text in YES -> Approval.ONCE
            else -> Approval.NO
        }
    }

    private fun badges(): List<Badge> = run.observation.table.entries.map { Badge(it.number, it.bounds) }

    // The numbers as the card's choices when there are at most OwnerPort.MAX_CHOICES of them and they run from 1, so that
    // choice number i answers the number i (plan 7F); otherwise none, and the owner gives the number.
    private fun choices(): List<String> {
        val numbers = numbered() ?: return emptyList()
        return if (numbers.size > OwnerPort.MAX_CHOICES) emptyList() else numbers.map(Int::toString)
    }

    // The highest number, which the card's keypad keeps to (plan 7F), when the numbers run from 1; otherwise 0, no range.
    private fun highest(): Int = numbered()?.size ?: 0

    private fun numbered(): List<Int>? = run.observation.table.entries.map { it.number }.takeIf { it == (1..it.size).toList() }

    override fun toString(): String = "LookCloser(screens=${calls.size})"

    companion object {
        const val MIN_SCORE = 0.8
        const val WHICH = "Which number should I use?"
        const val SECURE = "This screen cannot be captured (the app blocks screenshots)."
        const val NO_SCREENSHOT = "the screenshot failed"
        const val CHANGED = "The screen changed while the owner answered, so Kestrel took no screenshot."
        const val MOVED = "The screen moved while Kestrel captured it, so Kestrel took no screenshot."
        private const val CAPTURES = 2

        // A page of a cut text and the characters that the next page repeats of it (plan 9B, A78).
        const val PAGE = 4_000
        const val OVERLAP = 100

        // Kestrel learns of a move about 150 ms after it: an app's content-change events come at most every 100 ms, and
        // Android delivers them 50 ms later (the service's notificationTimeout). Once the event is in, the snapshot cache
        // itself waits for a quiet screen before it builds the next tree.
        private val YES = setOf("yes", "yes send it", "ok", "yes please", "sure")
        private val ALWAYS = setOf("always", "always for this app", "yes always")
        private val REFUSALS = setOf("no", "not", "never", "dont", "ne")
    }
}
