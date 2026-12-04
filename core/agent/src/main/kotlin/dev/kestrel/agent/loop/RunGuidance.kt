package dev.kestrel.agent.loop

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceKind
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.guidance.TaskScope
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Redactor

/**
 * The owner's instructions in one run (spec 22.5; D42 and D43; plan 8C), from the command's pinned [files] in the store's
 * order. Each file enters the run at most once, under Kestrel's header with its lines indented ([GuidanceText.file]),
 * redacted once by the run's [redactor] as it enters, so that its hidden characters go and a literal placeholder becomes
 * `(OTP_1)`; its words are never the owner's. The memory's files enter as guidance of the kind `MEMORY`
 * ([MemoryGuidance]): the notes of the files without `applyTo` in the standing block within their own budget, and a
 * scoped file at its points. Only a text that enters is redacted by the run's redactor: what a budget leaves out is
 * measured by a trial with a copy of its vault, so that the vault holds only what the model saw. Each part fills in the
 * files' order within its budget ([budgets]) and leaves out whole files, which its last lines name by their kind
 * ([GuidanceText.leftOut] for instructions, [GuidanceText.leftOutMemory] for the memory). The standing block ([standing])
 * holds the always-on files and the index; the run makes it
 * before anything else passes its redactor, so that its placeholders depend on the pinned files alone. The context holds
 * the scoped guidance of the run's start ([atStart]): the apps that the request names among the [launcher]'s, the app in
 * front, the kinds that the allowance holds and the contacts that the request names, each matched as the memory's keys and
 * the contact matcher match (`MemoryKeys.names`). Later points add only what is new to the run ([afterStep], [steered], and
 * the gate before a kind's first call, [beforeCall]), each within a point's budget and what is left of the run's; the
 * index's files load through `skill` ([search], [load]).
 */
internal class RunGuidance(
    private val files: List<InstructionFile>,
    private val budgets: GuidanceBudgets,
    private val redactor: Redactor,
    private val launcher: List<LauncherApp>,
) {
    /** A part of the run's messages that the guidance made: its text, redacted once, and the files that it holds. */
    class Part(val text: Redacted, val references: List<GuidanceReference>) {
        override fun toString(): String = "Part(text=${text.text.length}, references=${references.size})"
    }

    /** A search's [text], redacted once, which shows [count] matches. */
    class Found(val text: Redacted, val count: Int) {
        override fun toString(): String = "Found(text=${text.text.length}, count=$count)"
    }

    /** A loaded file: its [name] as the index shows it and its [text], both redacted once by the run's redactor. */
    class Loaded(val name: String, val text: Redacted) {
        override fun toString(): String = "Loaded(name=${name.length}, text=${text.text.length})"
    }

    // A file as it enters: its text, redacted once by the run's redactor.
    private class Entering(val file: InstructionFile, val text: Redacted)

    // The paths of the files that entered this run, in the standing block, the context, at a later point or by skill.
    private val entered = mutableSetOf<String>()

    // The always-on files that the standing block's budget left out, which the index lists and skill loads.
    private var leftOutAlways: List<InstructionFile> = emptyList()

    // The apps and kinds whose guidance the run has had, so that each point adds only what is new (spec 22.5.3).
    private val appsSeen = mutableSetOf<String>()
    private val kindsSeen = mutableSetOf<TaskScope>()

    /**
     * The standing block (spec 22.5.1): the always-on files within their budget, the line of what they left out, and the
     * index. Called before the run redacts anything else, so that it is the same for every command until the owner
     * approves a change.
     */
    fun standing(): Part? {
        val always = files.filter { it.applies == Applies.Always && it.kind == GuidanceKind.INSTRUCTIONS }
        val (kept, left) = fill(always, budgets.instructions)
        leftOutAlways = left
        // Spec 22.5.1: the notes of the memory files without applyTo, within their own budget, after the instructions.
        val notes = files.filter { it.applies == Applies.Always && it.kind == GuidanceKind.MEMORY }
        val (keptNotes, leftNotes) = fill(notes, budgets.notes)
        val text = listOfNotNull(joined(kept, left), joined(keptNotes, leftNotes), index()).joinToString("\n\n").takeIf { it.isNotEmpty() }
            ?: return null
        return Part(Redacted.kestrel(text), (kept + keptNotes).map { it.file.reference })
    }

    /**
     * The scoped guidance of the run's start (spec 22.5.3): the files whose scope names an app that the [request] names, the
     * app in [front] of the first checked observation, a kind of [kinds] (the allowance's), or a contact that the request
     * names, within the scoped guidance's budget.
     */
    fun atStart(request: String, front: String?, kinds: Set<TaskScope>): Part? {
        val words = Normalizer.words(request)
        val apps = launcher.filter { MemoryKeys.names(words, it.label) }.map { it.packageName } + listOfNotNull(front)
        appsSeen += apps
        kindsSeen += kinds
        return part(
            scoped { scope ->
                when (scope) {
                    is GuidanceScope.App -> apps.any(scope::matches)
                    is GuidanceScope.Task -> scope.scope in kinds
                    is GuidanceScope.Contact -> MemoryKeys.names(words, scope.name)
                }
            },
            budgets.scoped,
        )
    }

    /**
     * The guidance after a step (spec 22.5.3), one point within its budget: of the app in [front] when it is first in front
     * in this run, however it came there, and of the contacts that a data step's [named] text first names (`find_contact`,
     * `list_sms`, `list_calls`).
     */
    fun afterStep(front: String?, named: String?): Part? {
        val app = front?.takeIf { appsSeen.add(it) }
        val words = named?.let(Normalizer::words)
        if (app == null && words == null) return null
        return arriving { scope ->
            when (scope) {
                is GuidanceScope.App -> app != null && scope.matches(app)
                is GuidanceScope.Contact -> words != null && MemoryKeys.names(words, scope.name)
                is GuidanceScope.Task -> false
            }
        }
    }

    /**
     * The guidance after the owner's steering [words] (spec 22.5.3): of the apps and contacts that they name, and of the
     * kinds of [kinds] (the allowance after it) that it added.
     */
    fun steered(words: String, kinds: Set<TaskScope>): Part? {
        val folded = Normalizer.words(words)
        val apps = launcher.filter { MemoryKeys.names(folded, it.label) }.map { it.packageName }.filter { appsSeen.add(it) }
        val added = kinds - kindsSeen
        kindsSeen += added
        return arriving { scope ->
            when (scope) {
                is GuidanceScope.App -> apps.any(scope::matches)
                is GuidanceScope.Task -> scope.scope in added
                is GuidanceScope.Contact -> MemoryKeys.names(folded, scope.name)
            }
        }
    }

    /**
     * The gate before a call of [kind] (spec 22.5.3): the first time the run calls a kind, its guidance that the run has not
     * shown, or null; the run then does not run the call.
     */
    fun beforeCall(kind: TaskScope): Part? {
        if (!kindsSeen.add(kind)) return null
        return arriving { scope -> scope is GuidanceScope.Task && scope.scope == kind }
    }

    /** The index's files (spec 22.6.2): those that load on demand and the always-on files that the standing block left out. */
    fun indexed(): List<InstructionFile> = files.filter { it.applies == Applies.OnDemand && it.kind == GuidanceKind.INSTRUCTIONS } + leftOutAlways

    /**
     * The pinned instructions file of [name], its letter case, diacritics and script folded as the matcher folds them; null
     * when none. A memory file is never loaded by `skill` (plan 8E): `memory recall` reads the memory.
     */
    fun named(name: String): InstructionFile? =
        files.firstOrNull { it.kind == GuidanceKind.INSTRUCTIONS && Normalizer.normalize(it.name) == Normalizer.normalize(name) }

    /**
     * Whether [file] is in the request (spec 22.6.2): it entered by the standing block, the context or a message that every
     * request holds, or at a later step that [holds] says is still in the request; a file that skill loaded is not counted.
     */
    fun inContext(file: InstructionFile, holds: (Int) -> Boolean): Boolean =
        file.path in entered && file !in loaded && arrivedAt[file.path]?.let(holds) != false

    /**
     * [part] arrived in the result of [step], which a local model's budget may leave out; null when it arrived in a message
     * that every request holds (the owner's steering, the screen after a pause).
     */
    fun arrived(part: Part, step: Int?) {
        if (step != null) part.references.forEach { arrivedAt[it.path] = step }
    }

    /** The tokens of [file] as [load] would bring it now, measured by a trial, so that a load that does not fit changes nothing. */
    fun loadTokens(file: InstructionFile): Int = GuidanceText.tokens(trial { loading(file, it).text })

    /**
     * [file] as `skill` loads it (spec 22.6.2): under its header, redacted once by the run's redactor, cut at the budget of
     * a load with [GuidanceText.CUT_LINE], and its name as the index shows it. The file counts as entered from now on, so
     * that no scope adds it again.
     */
    fun load(file: InstructionFile): Loaded {
        entered += file.path
        loaded += file
        return Loaded(shownName(file, redactor), loading(file, redactor))
    }

    /**
     * The index's files whose name or description hold at least half of [query]'s words (spec 22.6.2), folded as the
     * matcher folds them, best first, at most 10 within the search's budget, each as the index shows it ([entry]); null when
     * none match. Each number of matches is measured by a trial; only the matches shown are redacted by the run's redactor.
     */
    fun search(query: String): Found? {
        val words = Normalizer.words(query).toSet()
        if (words.isEmpty()) return null
        val matches = indexed().map { file -> file to (Normalizer.words(file.name + " " + file.description.orEmpty()).toSet() intersect words).size }
            .filter { (_, hits) -> hits > 0 && hits * 2 >= words.size }
            .sortedWith(compareByDescending<Pair<InstructionFile, Int>> { it.second }.thenBy { it.first.name })
            .take(MAX_MATCHES)
            .map { it.first }
        fun text(shown: Int, with: Redactor) = (listOf(GuidanceText.INDEX_HEADER) + matches.take(shown).map { entry(it, full = true, with) }).joinToString("\n")
        val shown = (matches.size downTo 1).firstOrNull { GuidanceText.tokens(trial { with -> text(it, with) }) <= budgets.search } ?: return null
        return Found(Redacted.kestrel(text(shown, redactor)), shown)
    }

    /** The run's budget of loaded texts (spec 22.6.2). */
    val loadedBudget: Int get() = budgets.loaded

    // The step in whose result each file that arrived at a later point entered.
    private val arrivedAt = mutableMapOf<String, Int>()

    // The files that skill loaded, which a later point never adds again but which skill may load again once left out.
    private val loaded = mutableSetOf<InstructionFile>()

    // The guidance tokens that arrived during the run (spec 22.5.1: 3,000 in a run).
    private var arrived = 0

    // [matches]'s files that have not entered, within one point's budget and what is left of the run's.
    private fun arriving(matches: (GuidanceScope) -> Boolean): Part? {
        val part = part(scoped(matches), minOf(budgets.point, maxOf(0, budgets.run - arrived))) ?: return null
        arrived += GuidanceText.tokens(part.text.text)
        return part
    }

    // [file] as a load brings it with [with]: redacted whole as it enters, then cut at the load's budget, so that no part
    // of a secret across the cut is left readable. A cut of the redacted text is Kestrel's own text.
    private fun loading(file: InstructionFile, with: Redactor): Redacted {
        val entering = GuidanceText.entering(file.path, file.text, with, file.kind)
        val whole = entering.text
        if (GuidanceText.tokens(whole) <= budgets.skill) return entering
        var low = 0
        var high = whole.length
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (GuidanceText.tokens(cut(whole, mid)) <= budgets.skill) low = mid else high = mid - 1
        }
        return Redacted.kestrel(cut(whole, low))
    }

    // [text]'s first [length] characters, never inside a surrogate pair, and the line that says that it was cut.
    private fun cut(text: String, length: Int): String {
        val end = if (length > 0 && length < text.length && text[length - 1].isHighSurrogate()) length - 1 else length
        return text.substring(0, end).trimEnd() + "\n" + GuidanceText.CUT_LINE
    }

    // The scoped files that have not entered and that [matches] in one of their scopes, in the store's order.
    private fun scoped(matches: (GuidanceScope) -> Boolean): List<InstructionFile> = files.filter { file ->
        file.path !in entered && (file.applies as? Applies.Scoped)?.scopes?.any(matches) == true
    }

    // [candidates] within [budget], as one part, or null when none of them enters and none is left out.
    private fun part(candidates: List<InstructionFile>, budget: Int): Part? {
        val (kept, left) = fill(candidates, budget)
        val text = joined(kept, left) ?: return null
        return Part(Redacted.kestrel(text), kept.map { it.file.reference })
    }

    // The files of [candidates] that fit [budget] together, in their order, whole, marked as entered; and those left out.
    // Each is measured as it would enter, by a trial; only a file that enters is redacted by the run's redactor.
    private fun fill(candidates: List<InstructionFile>, budget: Int): Pair<List<Entering>, List<InstructionFile>> {
        var used = 0
        val kept = mutableListOf<Entering>()
        val left = mutableListOf<InstructionFile>()
        for (file in candidates) {
            val tokens = GuidanceText.tokens(trial { GuidanceText.entering(file.path, file.text, it, file.kind).text })
            if (used + tokens <= budget) {
                kept += Entering(file, GuidanceText.entering(file.path, file.text, redactor, file.kind))
                used += tokens
                entered += file.path
            } else {
                left += file
            }
        }
        return kept to left
    }

    // The text that [make] gives with a copy of the run's vault: the same text as the run's redactor would give now, but a
    // text that the run leaves out never puts its secrets into the vault, which holds only what the model saw.
    private fun trial(make: (Redactor) -> String): String = make(Redactor(redactor.vault.copy()))

    // The kept files' texts, apart by a blank line, and for each kind of the files left out, instructions first, the line
    // that names them ([leftOut]), whose names are shown as everywhere else ([shownName]: on one line, redacted), so that no
    // name starts a line of its own; null when there are neither.
    private fun joined(kept: List<Entering>, left: List<InstructionFile>): String? {
        val texts = kept.joinToString("\n\n") { it.text.text }
        val lines = left.groupBy { it.kind }.toSortedMap().map { (kind, files) -> leftOut(kind, files.map { shownName(it, redactor) }) }
        return (listOf(texts) + lines).filter { it.isNotEmpty() }.joinToString("\n").takeIf { it.isNotEmpty() }
    }

    // The one rule of the line that names the files of [kind] that a budget left out (plan 8E): instructions load through
    // skill by name, and the memory, which skill never loads, is read through memory.
    private fun leftOut(kind: GuidanceKind, names: List<String>): String = when (kind) {
        GuidanceKind.INSTRUCTIONS -> GuidanceText.leftOut(names)
        GuidanceKind.MEMORY -> GuidanceText.leftOutMemory(names)
    }

    /**
     * The index (spec 22.6.2): the files that load on demand and the always-on files that the standing block left out,
     * sorted by name, each `- <name>: <description>` ([entry]), within the index's budget: past it, the last entries show
     * their names only, and past that one line counts the rest. Each layout is measured by a trial; only the one shown is
     * redacted by the run's redactor.
     */
    private fun index(): String? {
        val entries = indexed().sortedWith(compareBy({ it.name.lowercase() }, { it.name }))
        if (entries.isEmpty()) return null
        // The first [full] entries in full, the rest of the first [shown] by name, and a line that counts the others.
        fun text(full: Int, shown: Int, with: Redactor): String {
            val lines = entries.take(shown).mapIndexed { at, file -> entry(file, at < full, with) } +
                listOfNotNull("${entries.size - shown} more; use skill with a query to find them.".takeIf { shown < entries.size })
            return (listOf(GuidanceText.INDEX_HEADER) + lines).joinToString("\n")
        }
        // The largest number of entries in full that fits, else names only, else fewer names.
        val layouts = (entries.size downTo 0).map { it to entries.size } + (entries.size - 1 downTo 0).map { 0 to it }
        val (full, shown) = layouts.firstOrNull { (full, shown) -> GuidanceText.tokens(trial { text(full, shown, it) }) <= budgets.index } ?: return null
        return text(full, shown, redactor)
    }

    // An entry of the index, `- <name>: <description>` when [full], else `- <name>`, on one line. The description is
    // redacted whole and then cut at 300 characters, so that no part of a secret across the cut is left readable.
    private fun entry(file: InstructionFile, full: Boolean, with: Redactor): String {
        val name = "- " + shownName(file, with)
        if (!full) return name
        val description = file.description?.let { ScreenText.cut(with.redact(oneLine(it)), GuidanceText.DESCRIPTION_LIMIT) } ?: GuidanceText.LEFT_OUT_DESCRIPTION
        return "$name: $description"
    }

    // A file's name as the index, a search and a load's line show it: on one line, redacted by [with].
    private fun shownName(file: InstructionFile, with: Redactor): String = with.redact(oneLine(file.name))

    // [text] with each line break of the one line rule ([Normalizer.lines]) as a space, so that an entry of the index, a
    // search's or a name stays one line.
    private fun oneLine(text: String): String = Normalizer.lines(text).joinToString(" ")

    override fun toString(): String = "RunGuidance(files=${files.size}, entered=${entered.size})"

    private companion object {
        const val MAX_MATCHES = 10
    }
}
