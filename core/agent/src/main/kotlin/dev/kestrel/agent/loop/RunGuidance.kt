package dev.kestrel.agent.loop

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.TaskScope
import dev.kestrel.agent.memory.TaskMemory
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Redactor

/**
 * The owner's instructions in one run (spec 22.5; D42 and D43; plan 8C), from the command's pinned [files] in the store's
 * order. Each file enters the run at most once, under Kestrel's header with its lines indented ([GuidanceText.file]),
 * redacted once by the run's [redactor] as it enters, so that its hidden characters go and a literal placeholder becomes
 * `(OTP_1)`; its words are never the owner's. Only a text that enters is redacted by the run's redactor: what a budget
 * leaves out is measured by a trial with a copy of its vault, so that the vault holds only what the model saw. Each part
 * fills in the files' order within its budget ([budgets]) and leaves out whole files, which its last line names
 * ([GuidanceText.leftOut]). The standing block ([standing]) holds the always-on files and the index; the run makes it
 * before anything else passes its redactor, so that its placeholders depend on the pinned files alone. The context holds
 * the scoped guidance of the run's start ([atStart]): the apps that the request names among the [launcher]'s, the app in
 * front, the kinds that the allowance holds and the contacts that the request names, each matched as route notes and the
 * contact matcher match (`TaskMemory.names`).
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

    // A file as it enters: its text, redacted once by the run's redactor.
    private class Entering(val file: InstructionFile, val text: String)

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
        val always = files.filter { it.applies == Applies.Always }
        val (kept, left) = fill(always, budgets.instructions)
        leftOutAlways = left
        val text = listOfNotNull(joined(kept, left), index()).joinToString("\n\n").takeIf { it.isNotEmpty() } ?: return null
        return Part(Redacted.kestrel(text), kept.map { it.file.reference })
    }

    /**
     * The scoped guidance of the run's start (spec 22.5.3): the files whose scope names an app that the [request] names, the
     * app in [front] of the first checked observation, a kind of [kinds] (the allowance's), or a contact that the request
     * names, within the scoped guidance's budget.
     */
    fun atStart(request: String, front: String?, kinds: Set<TaskScope>): Part? {
        val words = Normalizer.words(request)
        val apps = launcher.filter { TaskMemory.names(words, it.label) }.map { it.packageName } + listOfNotNull(front)
        appsSeen += apps
        kindsSeen += kinds
        return part(scoped { scope ->
            when (scope) {
                is GuidanceScope.App -> apps.any(scope::matches)
                is GuidanceScope.Task -> scope.scope in kinds
                is GuidanceScope.Contact -> TaskMemory.names(words, scope.name)
            }
        }, budgets.scoped)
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
            val tokens = GuidanceText.tokens(trial { GuidanceText.entering(file.path, file.text, it) })
            if (used + tokens <= budget) {
                kept += Entering(file, GuidanceText.entering(file.path, file.text, redactor))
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

    // The kept files' texts, apart by a blank line, and the line of those left out; null when there are neither.
    private fun joined(kept: List<Entering>, left: List<InstructionFile>): String? {
        val texts = kept.joinToString("\n\n") { it.text }
        val line = left.takeIf { it.isNotEmpty() }?.let { files -> redactor.redact(GuidanceText.leftOut(files.map { it.name })) }
        return listOf(texts, line.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n").takeIf { it.isNotEmpty() }
    }

    /**
     * The index (spec 22.6.2): the files that load on demand and the always-on files that the standing block left out,
     * sorted by name, each `- <name>: <description>` ([entry]), within the index's budget: past it, the last entries show
     * their names only, and past that one line counts the rest. Each layout is measured by a trial; only the one shown is
     * redacted by the run's redactor.
     */
    private fun index(): String? {
        val entries = (files.filter { it.applies == Applies.OnDemand } + leftOutAlways).sortedWith(compareBy({ it.name.lowercase() }, { it.name }))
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

    // An entry of the index, `- <name>: <description>` when [full], else `- <name>`. The description is redacted whole and
    // then cut at 300 characters, so that no part of a secret across the cut is left readable.
    private fun entry(file: InstructionFile, full: Boolean, with: Redactor): String {
        val name = "- " + with.redact(file.name)
        if (!full) return name
        val description = file.description?.let { ScreenText.cut(with.redact(it), GuidanceText.DESCRIPTION_LIMIT) } ?: GuidanceText.LEFT_OUT_DESCRIPTION
        return "$name: $description"
    }

    override fun toString(): String = "RunGuidance(files=${files.size}, entered=${entered.size})"
}
