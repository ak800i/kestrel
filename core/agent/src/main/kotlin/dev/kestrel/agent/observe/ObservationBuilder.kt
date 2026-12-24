package dev.kestrel.agent.observe

import dev.kestrel.agent.loop.ListRows
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.LabelWords
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.ScreenLine
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ReadingOrder
import dev.kestrel.screen.model.Region
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSignature
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTitle
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.ScrollAxis
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Turns a snapshot into the observation that the model reads (design D8 and D9 of sub-project 5; spec 11.3):
 *
 * ```
 * Observation 4 · App: Viber (com.viber.voip) · Screen: "Ana Petrović" · Keyboard: shown · Focus: [14]
 * Last: tapped "Ana Petrović" (row) → another screen
 * [3] ImageButton "Navigate up" @top-left
 * [14] EditText hint "Type a message…" value "" focused @bottom
 * [15]* Button "Send" @bottom-right
 * Notifications: hidden (2 showing; use list_notifications)
 * ```
 *
 * Every string from the screen is redacted in the redactor's one pass over the screen's texts in reading order (design
 * D17; spec 12.6), then cut, escaped and quoted through
 * [Quoting], which with datamarking removes the mark before the redaction and marks the quoted text (design D13 of
 * sub-project 6). The keyboard, agent-free apps, Play services and SystemUI (except a Quick Settings tile) never appear.
 */
class ObservationBuilder(
    private val redactor: Redactor,
    private val agentFree: AgentFreeApps,
    /** How untrusted text is quoted: the run's setting, with datamarking or without (design D13 of sub-project 6). */
    private val quoting: Quoting,
    private val parts: SystemUiParts = SystemUiParts.DEFAULT,
) {
    private class Line(
        val element: ScreenElement?,
        val windowId: Int,
        val bounds: IntRect,
        val actionable: Boolean,
        val raw: String?,
        /** What names the line as the model sees it, unredacted ([LineTexts.viewLabel]; an OCR line's text). */
        val view: String?,
        val region: Region,
        val star: Boolean,
        val order: Int,
    ) {
        var body = ""
        var shortBody: String? = null
        var shown = NO_LABEL
        var shortShown: String? = null

        /** The unredacted label of the short form, set by [describe] with [shortShown]: the row's first text. */
        var shortView: String? = null
        var short = false
        var isProtected = false
        var decoration = false
        var list: Int? = null
        var leftOutAfter = 0
        var ocrText: String? = null
        var content = false
        var redacted = false

        /** The row of a list that holds this line's element, when that row has a line of its own (plan 9B, A78). */
        var row: Line? = null

        /** The line's whole text, redacted, when the line cut it ([TableEntry.fullText]). */
        var fullText: String? = null

        // The one choice between the line's full and short form, which its text, its shown label and its unredacted label
        // all read, so that the label that a route's admission matches is the one that the model saw (plan 8E).
        private val shortened: Boolean get() = short && shortShown != null

        fun text(): String = if (shortened) shortBody!! else body

        fun shownLabel(): String = if (shortened) shortShown!! else shown

        fun viewLabel(): String? = if (shortened) shortView else view
    }

    fun build(input: ObservationInput): Observation {
        val snapshot = input.snapshot
        val elements = snapshot.elements
        val front = ScreenTree.frontWindow(snapshot)?.takeIf { shown(it) }
        val windows = snapshot.windows.filter { shown(it) }
        val shownIds = windows.map { it.id }.toSet()
        val largest = ScreenTree.appWindows(snapshot).maxOfOrNull { area(it.bounds) } ?: 0L
        val split = snapshot.windows.any { it.kind == WindowKind.SPLIT_SCREEN_DIVIDER }
        val dialogs = windows.filter { it.kind != WindowKind.SPLIT_SCREEN_DIVIDER && !isSystemUi(it) && !split && area(it.bounds) < largest * 0.9 }
            .map { it.id }.toSet()
        // A smaller app window that floats in front of the app's own and has no focus, such as a tip, takes the taps where it
        // shows while the app behind it may not (plan 9B, A78); an active one is the header's dialog.
        val activeId = snapshot.windows.firstOrNull { it.active }?.id
        val mainLayer = ScreenTree.appWindows(snapshot).maxByOrNull { area(it.bounds) }?.layer
        val popups = windows.filter { it.id in dialogs && it.id != activeId && it.kind == WindowKind.APPLICATION && mainLayer != null && it.layer > mainLayer }
            .map { it.id }.toSet()
        val keyboard = snapshot.windows.any { it.kind == WindowKind.INPUT_METHOD }
        // The focus counts where typing goes: a text field's, or any element's while the keyboard shows. Outside touch mode
        // Android focuses an app's first focusable view, which only keys move, and a model reads that as the one to press
        // (plan 9C, B20).
        val typingFocus = { element: ScreenElement -> element.focused && (element.editable || keyboard) }

        val visible = BooleanArray(elements.size)
        // A tile whose own view has no ID is known by a part inside it, such as Android 13's tile_label (plan 9B); a SystemUI
        // panel, such as Android 13's Internet panel, shows its controls as an app does (plan 9B's fix round 2).
        val tiles = parts.tiles(snapshot)
        val panels = parts.panels(snapshot)
        var notifications = 0
        for ((index, element) in elements.withIndex()) {
            val window = snapshot.windows.firstOrNull { it.id == element.windowId }
            if (window == null || window.id !in shownIds || hidden(element.packageName)) continue
            if (isSystemUi(window) && window.id !in panels) {
                val chain = listOf(index) + ScreenTree.ancestors(snapshot, index)
                if (parts.isNotification(element) && ScreenTree.ancestors(snapshot, index).none { parts.isNotification(elements[it]) }) notifications++
                val tile = chain.any { it in tiles }
                if (tile && chain.none { parts.isNotification(elements[it]) }) visible[index] = true
                // SystemUI's sliders, such as the brightness dialog's and the shade's, stay too (design D19 of sub-project 6).
                if (element.slider && element.enabled && chain.none { parts.isNotification(elements[it]) }) visible[index] = true
                continue
            }
            visible[index] = true
        }

        // A clickable element takes the text of the descendants that are not actionable; they get no line. A clickable
        // container of screen size (a fragment's root that stops touches) is no row, so its texts keep their lines.
        val owner = IntArray(elements.size) { -1 }
        for (index in elements.indices) {
            if (!visible[index] || actionable(elements[index]) || ownLabel(elements[index]) == null) continue
            val nearest = ScreenTree.ancestors(snapshot, index).firstOrNull { visible[it] && actionable(elements[it]) } ?: continue
            val parent = elements[nearest]
            if ((parent.clickable || parent.longClickable) && !parent.editable && !parent.scrollable && !screenSized(snapshot, parent)) {
                owner[index] = nearest
            }
        }
        val pieces = HashMap<Int, MutableList<String>>()
        val held = HashMap<Int, MutableList<Int>>()
        for (index in ReadingOrder.of(elements.indices.filter { owner[it] >= 0 }) { elements[it].bounds }) {
            pieces.getOrPut(owner[index]) { mutableListOf() } += ownLabel(elements[index])!!
            held.getOrPut(owner[index]) { mutableListOf() } += index
        }

        // Whether each element holds another, so that only a leaf that covers its window counts as a scrim, not a screen's root.
        val parents = BooleanArray(elements.size).also { holds -> elements.forEach { element -> element.parent?.let { holds[it] = true } } }
        val signature = ScreenSignature.of(snapshot)
        val previous = input.previous
        // Within one step a new window is another screen, so the stars compare the window too (review 1-2 N1).
        val stars = previous != null && previous.packageName == front?.packageName && previous.signature.windowId == signature.windowId &&
            previous.signature.sameScreen(signature)
        val lines = mutableListOf<Line>()
        val lineOf = HashMap<Int, Line>()
        val orders = windows.associate { window ->
            window.id to ReadingOrder.of(
                elements.indices.filter {
                    visible[it] && elements[it].windowId == window.id && owner[it] < 0 && (actionable(elements[it]) || ownLabel(elements[it]) != null)
                },
            ) { elements[it].bounds }
        }
        val ordered = windows.flatMap { orders.getValue(it.id) }
        val lineTexts = ordered.associateWith { texts(elements[it], pieces[it].orEmpty()) }
        val ocr = ReadingOrder.of(input.ocr.map { it to true } + input.maskedOcr.map { it to false }) { it.first.bounds }
        val pass = ScreenPass(snapshot, windows.map { orders.getValue(it.id) }, windows.indexOfFirst { it.id == front?.id }, ocr.map { it.first }, pieces.keys)
        // Each element's and OCR line's texts go through the redactor's one pass in the pass's order (spec 12.6), and each
        // gets its redacted form back by its line's position there. The copies of OCR lines that `look_closer` read twice
        // follow, each read on its own visual line as a text that the screen does not show as content, so that a copy
        // never stands between the boxes of a secret.
        val copies = input.ocrCopies
        val redaction = redactor.screen(
            pass.sources.mapIndexed { position, source ->
                if (source.element != null) {
                    ScreenLine(
                        lineTexts.getValue(source.element).parts(quoting::clean), pass.visualLine(position), pass.context(position),
                        interactive = interactive(snapshot, source.element), adjacent = pass.adjacent(position),
                    )
                } else {
                    ScreenLine(
                        listOf(ScreenLine.Part(quoting.clean(ocr[source.ocr!!].first.text))), pass.visualLine(position),
                        continues = pass.continues(position), adjacent = pass.adjacent(position),
                    )
                }
            } + copies.mapIndexed { index, copy ->
                ScreenLine(listOf(ScreenLine.Part(quoting.clean(copy.text), ScreenLine.Role.ASIDE)), pass.visualLineCount + index)
            },
        )
        for (window in windows) {
            // Regions above the keyboard, so that the keyboard never moves the app's bottom bar to another cell (review 3 I3).
            val area = ScreenTree.visibleArea(snapshot, window)
            for (index in orders.getValue(window.id)) {
                val element = elements[index]
                val texts = lineTexts.getValue(index)
                val raw = texts.raw()
                val line = Line(
                    element = element,
                    windowId = window.id,
                    bounds = element.bounds,
                    actionable = actionable(element),
                    raw = raw,
                    view = texts.viewLabel(),
                    region = Region.of(element.bounds, area),
                    star = stars && element.key !in previous.keys,
                    order = lines.size,
                )
                val position = pass.elementLine(index)
                line.redacted = redaction.changed(position)
                val secret = (listOf(index) + held[index].orEmpty()).any { elements[it].password || elements[it].dataSensitive }
                describe(
                    line, element, texts.with(redaction.lines[position]), texts, covers = !parents[index] && screenSized(snapshot, element), popup = window.id in popups,
                    secret = secret, focused = typingFocus(element),
                )
                line.isProtected = typingFocus(element) || element.editable || window.id in dialogs || element.key == input.lastTargetKey ||
                    LabelWords.categoryOf(raw) != null
                line.decoration = !line.actionable && (ScreenText.shortClass(element.className) == "Image" || (raw?.trim()?.length ?: 0) <= 1)
                line.list = ScreenTree.ancestors(snapshot, index).firstOrNull { elements[it].scrollable }
                lines += line
                lineOf[index] = line
            }
        }
        // A line inside a list's row names that row's line, so that a row's own date or checkbox is never read as another row's;
        // a list inside a scrolling container is no row of it.
        for ((index, line) in lineOf) {
            val row = ScreenTree.ancestors(snapshot, index).firstOrNull { ancestor ->
                lineOf[ancestor] != null && !ListRows.isList(elements[ancestor]) && elements[ancestor].parent?.let { ListRows.isList(elements[it]) } == true
            }
            line.row = row?.let(lineOf::get)
        }
        val ocrArea = front?.let { ScreenTree.visibleArea(snapshot, it) } ?: snapshot.windows.firstOrNull()?.bounds ?: IntRect(0, 0, 1, 1)
        // The bounds of the OCR lines that the observation leaves out but whose text the pass changed, for the masks (D20).
        val maskedBounds = mutableListOf<IntRect>()
        // The texts that the pass read and left unchanged: each element's line and the texts that a row took from inside it.
        val plain = lineOf.entries.filter { !it.value.redacted }.flatMap { (index, _) -> listOf(elements[index].key) + held[index].orEmpty().map { elements[it].key } }.toSet()
        for ((ocrIndex, ocrEntry) in ocr.withIndex()) {
            val (ocrLine, shown) = ocrEntry
            val position = pass.ocrLine(ocrIndex)
            if (!shown) {
                if (redaction.changed(position)) maskedBounds += ocrLine.bounds
                continue
            }
            lines += Line(null, front?.id ?: -1, ocrLine.bounds, true, ocrLine.text, ocrLine.text, Region.of(ocrLine.bounds, ocrArea), false, lines.size).apply {
                val quoted = quoting.quote(redaction.lines[position].single(), ScreenText.LABEL_LIMIT)
                body = ocrLine.vision?.let { role -> if (ocrLine.text.isEmpty()) "VISION $role" else "VISION $role $quoted" } ?: "OCR $quoted"
                this.shown = quoted
                ocrText = ocrLine.text
                content = ocrLine.content
                redacted = redaction.changed(position)
            }
        }
        // A copy is masked when the pass changed it or an OCR line that it overlaps, since it shows a part of that line.
        val changedOcr = ocr.indices.filter { redaction.changed(pass.ocrLine(it)) }.map { ocr[it].first.bounds }
        for ((index, copy) in copies.withIndex()) {
            val changed = redaction.changed(pass.sources.size + index) || changedOcr.any { it.intersect(copy.bounds) != null }
            if (changed) maskedBounds += copy.bounds
        }

        val fingerprint = appFingerprint(snapshot, windows, lines)
        val title = front?.let { ScreenTitle.of(snapshot, it, input.appLabel) }?.let { redactor.redact(quoting.clean(it)) }
        // The launcher label comes from the app, so it is redacted like screen text (review 3 nit 3).
        val shownApp = input.appLabel?.let { redactor.redact(quoting.clean(it)) }
        val header = { numbers: Map<Line, Int> ->
            val focus = lines.firstOrNull { it.element?.editable == true && typingFocus(it.element) } ?: lines.firstOrNull { it.element?.let(typingFocus) == true }
            listOfNotNull(
                "Observation ${input.step}",
                "App: " + appText(shownApp, front?.packageName),
                title?.let { "Screen: " + quoting.quote(it, ScreenText.LABEL_LIMIT) },
                "Keyboard: " + if (keyboard) "shown" else "hidden",
                focus?.let { numbers[it] }?.let { "Focus: [$it]" },
                "Dialog".takeIf { snapshot.windows.firstOrNull { it.active }?.id in dialogs },
                "Popup".takeIf { popups.isNotEmpty() },
            ).joinToString(" · ")
        }
        var dropped = 0
        fun render(): Pair<String, Map<Line, Int>> {
            val numbers = lines.withIndex().associate { (position, line) -> line to position + 1 }
            val out = mutableListOf(header(numbers))
            input.last?.let { out += Observation.LAST + it }
            for (line in lines) {
                out += "[${numbers[line]}]" + (if (line.star) "*" else "") + " " + line.text() + line.row?.let(numbers::get)?.let { " in row [$it]" }.orEmpty() + " @" + line.region.label
                if (line.leftOutAfter > 0) out += "(${line.leftOutAfter} lines left out)"
            }
            if (notifications > 0) out += "Notifications: hidden ($notifications showing; use list_notifications)"
            if (dropped > 0) out += "($dropped more elements; scroll or look closer to see them)"
            return out.joinToString("\n") to numbers
        }

        // Every line whose text the redactor changed, also one that the cap leaves out, so that a screenshot's masks
        // cover it (design D20; review 3-2 N1).
        val redactedBounds = lines.filter { it.redacted }.map { it.bounds } + maskedBounds
        var rendered = render()
        fun fits() = ScreenText.tokens(rendered.first) <= TOKEN_CAP
        if (!fits()) {
            lines.removeAll { it.decoration && !it.isProtected }
            rendered = render()
        }
        if (!fits()) {
            lines.forEach { it.short = true }
            rendered = render()
        }
        if (!fits()) {
            lines.filter { !it.actionable && !it.isProtected && it.list != null }.groupBy { it.list }.values.filter { it.size > 10 }.forEach { group ->
                val middle = group.subList(5, group.size - 5)
                group[4].leftOutAfter = middle.size
                lines.removeAll(middle.toSet())
            }
            rendered = render()
        }
        if (!fits()) {
            val anchors = lines.filter { it.element?.let(typingFocus) == true || (input.lastTargetKey != null && it.element?.key == input.lastTargetKey) }.map { it.bounds }
            val order = lines.filter { !it.isProtected && it.leftOutAfter == 0 }.sortedByDescending { line ->
                if (anchors.isEmpty()) line.order.toLong() else anchors.minOf { distance(it, line.bounds) }
            }
            // A running estimate, so that a screen of a thousand elements is not rendered once per dropped line (review 3
            // nit 8); the real text is rendered again whenever the estimate fits.
            var estimate = ScreenText.tokens(rendered.first)
            for (line in order) {
                if (estimate <= TOKEN_CAP) {
                    rendered = render()
                    if (fits()) break
                    estimate = ScreenText.tokens(rendered.first)
                }
                // An upper bound of the line's real cost (number, star, region and line break), so that the estimate
                // never stays above the real text and the cut stops near the cap (review 3-2 N2).
                estimate -= ScreenText.tokens("[${lines.size}]* " + line.text() + " @" + line.region.label) + 1
                lines.remove(line)
                dropped++
            }
            rendered = render()
        }

        val (text, numbers) = rendered
        val entries = lines.map { line ->
            val element = line.element
            TableEntry(
                number = numbers.getValue(line),
                key = element?.key,
                label = element?.label ?: line.ocrText,
                shownLabel = line.shownLabel(),
                viewLabel = line.viewLabel(),
                className = element?.className,
                packageName = element?.packageName ?: front?.packageName,
                windowId = line.windowId,
                bounds = line.bounds,
                editable = element?.editable ?: false,
                password = element?.password ?: false,
                checkable = element?.checkable ?: false,
                checked = element?.checked ?: false,
                scrollable = element?.scrollable ?: false,
                scrollAxis = element?.scrollAxis,
                ocr = element == null,
                content = line.content,
                redacted = line.redacted,
                slider = element?.slider ?: false,
                sliderPercent = element?.sliderPercent,
                fullText = line.fullText,
            )
        }
        return Observation(
            step = input.step,
            text = text,
            table = ObservationTable(entries, redactedBounds, front?.id, plain),
            packageName = front?.packageName,
            appLabel = input.appLabel,
            title = title,
            signature = signature,
            keys = lineOf.values.mapNotNull { it.element?.key }.toSet(),
            notifications = notifications,
            shownAppLabel = shownApp,
            quoting = quoting,
            betweenScreens = ScreenTree.betweenScreens(snapshot),
            fingerprint = fingerprint,
        )
    }

    /**
     * Only content owned by a shown application window counts (spec 11.7), and the Quick Settings tiles that the
     * observation keeps of SystemUI's shade (D9; plan 9C, Task 22). A window's kind decides it, not its package: an activity
     * of SystemUI's, such as its brightness dialog, is a screen like any app's, while its status bar and the rest of its
     * shade are system windows and never count. Work before [build]'s prompt cap: an
     * overlay can displace an app row from the prompt without changing that row. OCR comes from pixels, not nodes:
     * its box must lie wholly in one window, with no higher window covering even part of it.
     */
    private fun appFingerprint(snapshot: ScreenSnapshot, windows: List<WindowSummary>, lines: List<Line>): String? {
        val apps = windows.filter { it.kind == WindowKind.APPLICATION }
        // The Quick Settings tiles that the observation keeps of SystemUI's shade (D9) are what the run sees there, so that
        // opening them all from the shade's quick row is something new (plan 9C, Task 22).
        val at = snapshot.elements.withIndex().associate { it.value.key to it.index }
        val kept = parts.tiles(snapshot)
        val tiles = lines.filter { line -> line.element?.let { at[it.key] }?.let { it in kept } == true }
        if (apps.isEmpty() && tiles.isEmpty()) return null
        val rows = lines.groupBy { line ->
            line.element?.windowId ?: snapshot.windows.firstOrNull { it.bounds.intersect(line.bounds) != null }
                ?.takeIf { it.bounds.contains(line.bounds) }?.id
        }
        val content = buildString {
            // Lengths keep app-controlled text from introducing field or window boundaries.
            fun field(value: String) {
                append(value.length).append(':').append(value)
            }
            for (window in apps) {
                val owned = rows[window.id].orEmpty()
                // A full-screen shade can leave the window in the list without exposing its tree.
                if (owned.isEmpty() && snapshot.windowsAbove(window.id).any { it.contains(window.bounds) }) continue
                field(window.packageName.orEmpty())
                field(ScreenText.bare(ScreenTitle.of(snapshot, window, null) ?: window.title.orEmpty(), ScreenText.LABEL_LIMIT))
                field(owned.size.toString())
                for (line in owned) {
                    field(line.body)
                    field(Region.of(line.bounds, window.bounds).label)
                }
            }
            if (tiles.isNotEmpty()) {
                field(SystemUiIds.PACKAGE)
                field(tiles.size.toString())
                for (line in tiles) field(line.body)
            }
        }
        if (content.isEmpty()) return null
        return MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /**
     * The texts of an element's line in the order in which the screen's one redaction pass reads them ([parts]): a field's
     * name and value (not a password's), or its own label and every text of its row (repeats included, as the screen
     * shows them), or its suggested name, and its state description. [with] gives the same texts in their redacted form,
     * by position; only the display leaves out a repeated label ([labels]), after the redaction.
     */
    private class LineTexts(
        val editable: Boolean,
        val name: String?,
        val hint: Boolean,
        val value: String?,
        val own: String?,
        val control: Boolean,
        val pieces: List<String>,
        val suggested: String?,
        val state: String?,
    ) {
        /** The labels that the line shows: its own label and its row's texts, each once. */
        val labels: List<String> = (listOfNotNull(own) + pieces).distinct()

        val row: Boolean get() = pieces.isNotEmpty()

        /**
         * The line's texts, each [clean]ed, with its role on the screen (spec 12.6): a field's value; the own label of a
         * clickable element, a control; the label of an element that is not clickable and the texts of a row, plain text;
         * a field's name (its description, or its hint, which an empty field shows but which holds no value), the
         * suggested name and the state description, texts that the screen does not show as content.
         */
        fun parts(clean: (String) -> String): List<ScreenLine.Part> {
            fun part(text: String?, role: ScreenLine.Role) = text?.let { ScreenLine.Part(clean(it), role) }
            val ownRole = if (control) ScreenLine.Role.CONTROL else ScreenLine.Role.TEXT
            return listOfNotNull(part(name, ScreenLine.Role.ASIDE), part(value, ScreenLine.Role.VALUE), part(own, ownRole)) +
                pieces.map { ScreenLine.Part(clean(it), ScreenLine.Role.TEXT) } +
                listOfNotNull(part(suggested, ScreenLine.Role.ASIDE), part(state, ScreenLine.Role.ASIDE))
        }

        fun with(redacted: List<String>): LineTexts {
            val next = redacted.iterator()
            fun take(text: String?) = text?.let { next.next() }
            return LineTexts(editable, take(name), hint, take(value), take(own), control, pieces.map { next.next() }, take(suggested), take(state))
        }

        /** The row's labels as the observation shows them: all of them, joined by " · ", so that a row's every text stays with it (plan 9B, A78). */
        fun shownLabels(): String? = labels.joinToString(" · ").ifEmpty { null }

        /**
         * What names the line in the observation, the one rule that [describe] renders and that a route's admission matches
         * a model-written label against (plan 8E): a field's name, else [shownLabels], else the suggested name. A line
         * that an observation over its cap shows short is named by its first label instead (`Line.viewLabel`).
         */
        fun viewLabel(): String? = if (editable) name else shownLabels() ?: suggested

        /** The line's raw text: a field's name and value, or its labels. */
        fun raw(): String? = if (editable) listOfNotNull(name, value).joinToString(" ") else shownLabels()
    }

    private fun texts(element: ScreenElement, pieces: List<String>): LineTexts {
        val state = element.stateDescription?.trim()?.takeIf { it.isNotEmpty() }
        if (element.editable) {
            val name = fieldName(element)
            val value = element.text.orEmpty().takeUnless { element.password }
            return LineTexts(true, name?.first, name?.second == true, value, null, false, emptyList(), null, state)
        }
        val own = ownLabel(element)
        val suggested = element.suggestedName.takeIf { own == null && pieces.isEmpty() }
        return LineTexts(false, null, false, null, own, element.clickable || element.longClickable, pieces, suggested, state)
    }

    /**
     * Fills the line's text after its number and before its region, and the label that the table keeps, from its redacted
     * [texts]; [unredacted] gives the short form's label as the model sees it, unredacted, beside its shown form. A [secret]
     * line, a password or data-sensitive element or a row that holds one, keeps no whole text past its cut (plan 9B, A79).
     */
    private fun describe(
        line: Line,
        element: ScreenElement,
        texts: LineTexts,
        unredacted: LineTexts,
        covers: Boolean,
        popup: Boolean,
        secret: Boolean,
        focused: Boolean,
    ) {
        val kind = ScreenText.shortClass(element.className)
        val words = mutableListOf(kind)

        // A text that the line cuts says so with its whole length, and the table keeps it for look_closer (plan 9B, A78).
        fun cut(whole: String?, limit: Int) {
            if (secret || whole == null || whole.length <= limit) return
            line.fullText = whole
            words += "(cut from ${whole.length} characters)"
        }
        if (element.editable) {
            if (texts.name != null) {
                val quoted = quoting.quote(texts.name, ScreenText.LABEL_LIMIT)
                words += if (texts.hint) "hint $quoted" else quoted
                line.shown = quoted
            }
            if (element.password) {
                words += "password"
            } else {
                words += "value " + quoting.quote(texts.value.orEmpty(), ScreenText.VALUE_LIMIT)
                cut(texts.value, ScreenText.VALUE_LIMIT)
            }
        } else {
            when {
                texts.labels.isNotEmpty() -> {
                    val limit = when {
                        texts.row -> ScreenText.ROW_LIMIT
                        actionable(element) -> ScreenText.LABEL_LIMIT
                        else -> ScreenText.VALUE_LIMIT
                    }
                    line.shown = quoting.quote(texts.shownLabels()!!, limit)
                    words += line.shown
                    cut(texts.shownLabels(), limit)
                    if (texts.labels.size > 1) {
                        line.shortShown = quoting.quote(texts.labels.first(), ScreenText.LABEL_LIMIT)
                        line.shortView = unredacted.labels.first()
                    }
                }
                texts.suggested != null -> {
                    line.shown = "id " + quoting.quote(texts.suggested, ScreenText.LABEL_LIMIT)
                    words += line.shown
                }
            }
        }
        val states = states(element, texts.state, focused) +
            listOfNotNull(SCRIM.takeIf { covers && texts.labels.isEmpty() && (element.clickable || element.longClickable) }, POPUP.takeIf { popup })
        line.body = (words + states).joinToString(" ")
        line.shortShown?.let { line.shortBody = (listOf(kind, it) + states).joinToString(" ") }
    }

    private fun states(element: ScreenElement, state: String?, focused: Boolean): List<String> = buildList {
        if (element.slider) element.sliderPercent?.let { add("value $it%") }
        if (element.checkable) add(if (element.checked) "checked" else "unchecked")
        if (element.selected) add("selected")
        if (!element.enabled) add("disabled")
        if (focused) add("focused")
        if (ElementAction.COLLAPSE in element.actions) {
            add("expanded")
        } else if (ElementAction.EXPAND in element.actions) {
            add("collapsed")
        }
        state?.let { add(quoting.quote(it, ScreenText.LABEL_LIMIT)) }
        if (element.scrollable) add(scroll(element))
    }

    /** The directions in which [element] scrolls, from its actions and its axis; "scroll" alone when they are unknown. */
    private fun scroll(element: ScreenElement): String {
        val actions = element.actions
        val directions = linkedSetOf<String>()
        val axis = element.scrollAxis
        for (direction in listOf("up", "down", "left", "right")) {
            val explicit = when (direction) {
                "up" -> ElementAction.SCROLL_UP in actions || (axis == ScrollAxis.VERTICAL && ElementAction.SCROLL_BACKWARD in actions)
                "down" -> ElementAction.SCROLL_DOWN in actions || (axis == ScrollAxis.VERTICAL && ElementAction.SCROLL_FORWARD in actions)
                "left" -> ElementAction.SCROLL_LEFT in actions || (axis == ScrollAxis.HORIZONTAL && ElementAction.SCROLL_BACKWARD in actions)
                else -> ElementAction.SCROLL_RIGHT in actions || (axis == ScrollAxis.HORIZONTAL && ElementAction.SCROLL_FORWARD in actions)
            }
            if (explicit) directions += direction
        }
        if (directions.isEmpty()) return "scroll"
        val more = directions.map { MORE.getValue(it) }
        val repeat = if ("down" in directions) " repeat: read pages" else ""
        return "scroll ${directions.joinToString("/")} (more ${more.joinToString(" and ")})$repeat"
    }

    private fun shown(window: WindowSummary): Boolean =
        window.kind != WindowKind.INPUT_METHOD && window.kind != WindowKind.SPLIT_SCREEN_DIVIDER && !hidden(window.packageName)

    private fun hidden(packageName: String?): Boolean = agentFree.isAgentFree(packageName) || packageName == AgentFreeApps.PLAY_SERVICES

    private fun isSystemUi(window: WindowSummary): Boolean = window.packageName == SystemUiIds.PACKAGE

    /**
     * Whether the element at [index] is interactive for the redactor (spec 12.6): it is clickable, long-clickable or
     * editable, or an ancestor receives its click, as a tab's or a chip's clickable layout does for the text inside it.
     * A clickable container of screen size receives no click of its own (it only stops touches), so it does not count.
     */
    private fun interactive(snapshot: ScreenSnapshot, index: Int): Boolean {
        val element = snapshot.elements[index]
        if (element.clickable || element.longClickable || element.editable) return true
        return ScreenTree.ancestors(snapshot, index).any { ancestor ->
            val parent = snapshot.elements[ancestor]
            (parent.clickable || parent.longClickable) && !screenSized(snapshot, parent)
        }
    }

    /** Whether [element] covers at least three quarters of its window's visible area, as a screen's root or a fragment's does. */
    private fun screenSized(snapshot: ScreenSnapshot, element: ScreenElement): Boolean {
        val window = snapshot.windows.firstOrNull { it.id == element.windowId } ?: return false
        val visible = ScreenTree.visibleArea(snapshot, window)
        val covered = element.bounds.intersect(visible)?.let { area(it) } ?: return false
        return covered * 4 >= area(visible) * 3
    }

    /**
     * The header's app: its label and package, both escaped, because an app chooses both itself (review 3 I1); the label is
     * marked with datamarking (design D13 of sub-project 6), and a package's name has no spaces.
     */
    private fun appText(label: String?, packageName: String?): String {
        val name = label?.trim()?.takeIf { it.isNotEmpty() }?.let { quoting.bare(it, ScreenText.LABEL_LIMIT) }
        val pkg = packageName?.let { ScreenText.bare(it, ScreenText.LABEL_LIMIT) }
        return when {
            name != null && pkg != null -> "$name ($pkg)"
            else -> name ?: pkg ?: "none"
        }
    }

    companion object {
        /** An observation's cap in tokens (spec 11.3), which the history budget's floor counts twice (D54). */
        const val TOKEN_CAP = 2500
        private const val NO_LABEL = "(no label)"

        // The states of plan 9B, A78: a clickable element without a label that covers its window, as a scrim behind a popup
        // does, and an element of a popup in front of the app.
        const val SCRIM = "covers the window"
        const val POPUP = "popup"
        private val MORE = mapOf("up" to "above", "down" to "below", "left" to "left", "right" to "right")

        private fun actionable(element: ScreenElement): Boolean =
            element.clickable || element.longClickable || element.editable || element.checkable || element.scrollable || element.slider

        /**
         * The label's sources in spec 9.2's order, with the tooltip last. A text that shows nothing once the screen text's
         * cleaning removed its hidden characters ([Normalizer.visible]), such as an icon font's glyph or a zero-width space,
         * is no label (plan 9B's fix round 1: a notes app's icons made every observation of it fail).
         */
        private fun ownLabel(element: ScreenElement): String? =
            listOf(element.text, element.contentDescription, element.supplementalDescription, element.hint, element.tooltip)
                .firstNotNullOfOrNull { it?.trim()?.takeIf(::named) }

        // Whether [text] shows anything once the screen text's cleaning removed its hidden characters.
        private fun named(text: String): Boolean = Normalizer.visible(text).isNotBlank()

        /** A field's name and whether it is its hint: its own description, supplemental description, else its hint. */
        private fun fieldName(element: ScreenElement): Pair<String, Boolean>? {
            listOf(element.contentDescription, element.supplementalDescription).firstNotNullOfOrNull { it?.trim()?.takeIf(::named) }
                ?.let { return it to false }
            element.hint?.trim()?.takeIf(::named)?.let { return it to true }
            return element.tooltip?.trim()?.takeIf(::named)?.let { it to false }
        }

        private fun area(bounds: IntRect): Long = bounds.width.toLong() * bounds.height

        private fun distance(a: IntRect, b: IntRect): Long = abs(a.centerX - b.centerX).toLong() + abs(a.centerY - b.centerY)
    }
}
