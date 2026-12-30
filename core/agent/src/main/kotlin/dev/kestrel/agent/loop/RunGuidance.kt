package dev.kestrel.agent.loop

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceKind
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.guidance.PinnedSkill
import dev.kestrel.agent.guidance.SkillLink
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
 * the gate before a kind's first call, [beforeCall]), each within a point's budget and what is left of the run's.
 *
 * The command's pinned [skills] (spec 22.6; plan 8F) join the index and load through `skill` with the instructions files
 * ([indexed], [named], [search], [load], [loadFile]): a skill under its header with its version and the line of its
 * linked files, and a linked file under its own header, each one bounded text ([GuidanceText.skillText]). A skill with
 * `disable-model-invocation` is in no index and no search, and loads only in a command that the owner [started] with its
 * `/` ([mayLoad]); that skill enters the context at the run's start as a load ([started]).
 *
 * For the learning loop (spec 22.8.2; plan 8H) it keeps what the run's requests held: a part or a load that it made is
 * present once the run sends its next request ([sent]), so that guidance that arrived after the run's last request, or a
 * standing block of a run that only replayed a routine, counts for nothing ([present], [presentMemory], [presentSkills]).
 * By the same rule it counts the tokens of the standing block and of each distinct guidance text that a sent request held,
 * for spec 22.9.4's counts (plan 8I: [standingTokens], [guidanceTokens]).
 */
internal class RunGuidance(
    files: List<InstructionFile>,
    private val skills: List<PinnedSkill>,
    private val budgets: GuidanceBudgets,
    private val redactor: Redactor,
    private val launcher: List<LauncherApp>,
    started: String?,
) {
    /** A part of the run's messages that the guidance made: its text, redacted once, and the files that it holds. */
    class Part(val text: Redacted, val references: List<GuidanceReference>) {
        /** Its tokens by the budgets' one rule ([GuidanceText.tokens]). */
        val tokens: Int by lazy { GuidanceText.tokens(text.text) }

        override fun toString(): String = "Part(text=${text.text.length}, references=${references.size})"

        companion object {
            /** [parts] as one part, their texts apart by a blank line, in their order; null when there are none. */
            fun joined(parts: List<Part>): Part? = parts.takeIf { it.isNotEmpty() }
                ?.let { Part(Redacted.kestrel(it.joinToString("\n\n") { part -> part.text.text }), it.flatMap(Part::references)) }
        }
    }

    /** A search's [text], redacted once, which shows [count] matches. */
    class Found(val text: Redacted, val count: Int) {
        override fun toString(): String = "Found(text=${text.text.length}, count=$count)"
    }

    /**
     * A loaded text: its [name] as the index shows it, the [file] of a skill as the result line shows it, and its [text],
     * each redacted once by the run's redactor.
     */
    class Loaded(val name: String, val file: String?, val text: Redacted) {
        override fun toString(): String = "Loaded(name=${name.length}, file=${file?.length}, text=${text.text.length})"
    }

    /** A text that the index lists and `skill` loads by its name (spec 22.6.2): an instructions file or a skill. */
    sealed interface Named {
        val name: String
        val description: String?

        /** Its path in the store, by which the run knows what it loaded. */
        val path: String

        /** The time of its last successful use as the command's guidance read it, null when never used (plan 8H). */
        val lastUse: Long?

        class Instructions(val file: InstructionFile) : Named {
            override val name: String get() = file.name
            override val description: String? get() = file.description
            override val path: String get() = file.path
            override val lastUse: Long? get() = file.lastUse

            override fun toString(): String = "Instructions($file)"
        }

        class Skill(val skill: PinnedSkill) : Named {
            override val name: String get() = skill.name
            override val description: String get() = skill.description
            override val path: String get() = skill.path
            override val lastUse: Long? get() = skill.lastUse

            override fun toString(): String = "Skill($skill)"
        }
    }

    private var files = files

    /** The run changed the memory itself: a file of [memory] that has not entered yet enters as the command reads it now (spec 22.5.2). */
    fun changed(memory: List<InstructionFile>) {
        files = files.filter { it.kind == GuidanceKind.INSTRUCTIONS } + memory
    }

    // The skill that the owner started with its `/` (spec 22.6.3), when the pin holds it usable and user-invocable.
    private val startedSkill: PinnedSkill? = started?.let { name -> skills.firstOrNull { it.name == name && it.userInvocable } }

    // Whether the started skill entered the context ([started]).
    private var startedIn = false

    /** The tokens of the started skill in the context, which count in the run's budget of loaded texts (spec 22.6.3). */
    var startedTokens: Int = 0
        private set

    // A file as it enters: its text, redacted once by the run's redactor.
    private class Entering(val file: InstructionFile, val text: Redacted)

    // The paths of the files that entered this run, in the standing block, the context, at a later point or by skill.
    private val entered = mutableSetOf<String>()

    // Plan 8H ("Changes to the design" 7 and 11): the files and skills of the parts and loads that the run made, which wait
    // for its next request, and those that a sent request held.
    private val enteringFiles = linkedSetOf<InstructionFile>()
    private val presentFiles = linkedSetOf<InstructionFile>()
    private val enteringSkills = linkedSetOf<GuidanceReference>()
    private val presentSkills = linkedSetOf<GuidanceReference>()

    // Plan 8I (spec 22.9.4): the tokens of the standing block that the run made, and of each guidance text that it made
    // after it, by its identity ([Made]), which wait for the run's next request, and those that a sent request held; and
    // whether a request has gone.
    private var standingMade = 0
    private val enteringTexts = linkedMapOf<Made, Int>()
    private val presentTexts = linkedMapOf<Made, Int>()
    private var requested = false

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
        return Part(Redacted.kestrel(text), (kept + keptNotes).map { it.file.reference }).also { standingMade = it.tokens }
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

    /**
     * The index's texts (spec 22.6.2): the skills that the model may start, the instructions files that load on demand and
     * the always-on files that the standing block left out, but not a file that a skill of its name hides from `skill`
     * ([named]), which no load by that name would bring.
     */
    fun indexed(): List<Named> =
        skills.filter { it.modelInvocable }.map(Named::Skill) +
            (files.filter { it.applies == Applies.OnDemand && it.kind == GuidanceKind.INSTRUCTIONS } + leftOutAlways)
                .filterNot { file -> skills.any { it.name == file.name && mayLoad(it) } }
                .map(Named::Instructions)

    /**
     * The pinned text of [name] (spec 22.6.2; plan 8F, change to the design 2): a skill that `skill` may load by its exact
     * name first ([mayLoad]), then an instructions file, its letter case, diacritics and script folded as the matcher folds
     * them, then a skill that the owner starts himself, which [mayLoad] refuses; null when none. So a skill hides an
     * instructions file of its name only when it loads (fix 93). A memory file is never loaded by `skill` (plan 8E):
     * `memory recall` reads the memory.
     */
    fun named(name: String): Named? = skills.firstOrNull { it.name == name && mayLoad(it) }?.let(Named::Skill)
        ?: files.firstOrNull { it.kind == GuidanceKind.INSTRUCTIONS && Normalizer.normalize(it.name) == Normalizer.normalize(name) }?.let(Named::Instructions)
        ?: skills.firstOrNull { it.name == name }?.let(Named::Skill)

    /**
     * Whether `skill` may load [skill] and its files (spec 22.6.3): a skill with `disable-model-invocation` only in a
     * command that the owner started with its `/`.
     */
    fun mayLoad(skill: PinnedSkill): Boolean = skill.modelInvocable || skill === startedSkill

    /**
     * Whether [named] is in the request (spec 22.6.2): a file that entered by the standing block, the context or a message
     * that every request holds, or at a later step that [holds] says is still in the request, but not a file that skill
     * loaded; or the skill that the owner started, which the context holds.
     */
    fun inContext(named: Named, holds: (Int) -> Boolean): Boolean = when (named) {
        is Named.Instructions -> named.path in entered && named.path !in loaded && arrivedAt[named.path]?.let(holds) != false
        is Named.Skill -> startedIn && named.skill === startedSkill
    }

    /**
     * [part] arrived in the result of [step], which a compaction may leave out (D54); null when it arrived in a message
     * that every request holds (the owner's steering, the screen after a pause).
     */
    fun arrived(part: Part, step: Int?) {
        if (step != null) part.references.forEach { arrivedAt[it.path] = step }
    }

    /** The tokens of [named] as [load] would bring it now, measured by a trial, so that a load that does not fit changes nothing. */
    fun loadTokens(named: Named): Int = GuidanceText.tokens(trial { loading(named, it).text })

    /**
     * [named] as `skill` loads it (spec 22.6.2): under its header, redacted once by the run's redactor, cut at the budget of
     * a load with [GuidanceText.CUT_LINE], a skill with the line of its linked files, and its name as the index shows it.
     * An instructions file counts as entered from now on, so that no scope adds it again.
     */
    fun load(named: Named): Loaded {
        when (named) {
            is Named.Instructions -> {
                entered += named.path
                loaded += named.path
                enteringFiles += named.file
            }
            is Named.Skill -> enteringSkills += named.skill.reference
        }
        val text = loading(named, redactor)
        made(Made.Load(named.path), GuidanceText.tokens(text.text))
        return Loaded(shownName(named.name, redactor), null, text)
    }

    /** The tokens of [link]'s [text] as [loadFile] would bring it now, measured by a trial. */
    fun fileTokens(link: SkillLink, text: String): Int = GuidanceText.tokens(trial { fileLoading(link, text, it).text })

    /**
     * The [text] of [skill]'s linked file [link] as `skill` loads it (spec 22.6.2): under its header, redacted once by the
     * run's redactor and cut at the budget of a file, with the skill's name and the file as the result line shows them. The
     * skill counts as used by its `SKILL.md` (plan 8H, "Changes to the design" 11).
     */
    fun loadFile(skill: PinnedSkill, link: SkillLink, text: String): Loaded {
        enteringSkills += skill.reference
        val file = fileLoading(link, text, redactor)
        made(Made.Load(link.path), GuidanceText.tokens(file.text))
        return Loaded(shownName(skill.name, redactor), shownName(link.file, redactor), file)
    }

    /**
     * The skill that the owner started with its `/` (spec 22.6.3; plan 8F), as a load at the run's start: under its header
     * with the line of its linked files, redacted once by the run's redactor, counted in the run's budget of loaded texts
     * ([startedTokens]); null when the pin holds no such skill that he may start.
     */
    fun started(): Part? {
        val skill = startedSkill ?: return null
        val part = Part(loading(Named.Skill(skill), redactor), listOf(skill.reference))
        startedIn = true
        startedTokens = part.tokens
        enteringSkills += skill.reference
        made(Made.Load(skill.path), part.tokens)
        return part
    }

    /**
     * A request that holds every part and load that the run made so far went to the model (spec 22.8.2; plan 8H, "Changes
     * to the design" 7): from now on they are present.
     */
    fun sent() {
        requested = true
        presentFiles += enteringFiles
        enteringFiles.clear()
        presentSkills += enteringSkills
        enteringSkills.clear()
        enteringTexts.forEach { (made, tokens) -> presentTexts.putIfAbsent(made, tokens) }
        enteringTexts.clear()
    }

    /** The tokens of the standing block as it entered the run's first request (spec 22.9.4; plan 8I); 0 while none went. */
    val standingTokens: Int get() = if (requested) standingMade else 0

    /**
     * The sum of the tokens of each distinct guidance text that a sent request held after the standing block (spec 22.9.4;
     * plan 8I): the scoped parts, the loads, the linked files and the skill started with `/`, each as it first entered.
     */
    val guidanceTokens: Int get() = presentTexts.values.sum()

    /** The instructions files that a sent request held (plan 8H), in the order in which they entered; never a memory file. */
    fun present(): List<GuidanceReference> = presentFiles.filter { it.kind == GuidanceKind.INSTRUCTIONS }.map { it.reference }

    /** The memory items whose guidance a sent request held (plan 8H), whose entries the run's memory counts. */
    fun presentMemory(): List<GuidanceReference> = presentFiles.filter { it.kind == GuidanceKind.MEMORY }.map { it.reference }

    /** The skills that a sent request held loaded, started with `/` or with a linked file loaded (plan 8H), each by its `SKILL.md`. */
    fun presentSkills(): List<GuidanceReference> = presentSkills.toList()

    /**
     * The index's texts whose name or description hold at least half of [query]'s words (spec 22.6.2), folded as the
     * matcher folds them, best first, at most 10 within the search's budget, each as the index shows it ([entry]); null when
     * none match. A skill with `disable-model-invocation` is in no index, so no search finds it. Each number of matches is
     * measured by a trial; only the matches shown are redacted by the run's redactor.
     */
    fun search(query: String): Found? {
        val words = Normalizer.words(query).toSet()
        if (words.isEmpty()) return null
        val matches = indexed().map { named -> named to (Normalizer.words(named.name + " " + named.description.orEmpty()).toSet() intersect words).size }
            .filter { (_, hits) -> hits > 0 && hits * 2 >= words.size }
            .sortedWith(compareByDescending<Pair<Named, Int>> { it.second }.thenBy { it.first.name })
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

    // The paths of the instructions files that skill loaded, which a later point never adds again but which skill may load
    // again once left out.
    private val loaded = mutableSetOf<String>()

    // The guidance tokens that arrived during the run (spec 22.5.1: 3,000 in a run).
    private var arrived = 0

    // [matches]'s files that have not entered, within one point's budget and what is left of the run's.
    private fun arriving(matches: (GuidanceScope) -> Boolean): Part? {
        val part = part(scoped(matches), minOf(budgets.point, maxOf(0, budgets.run - arrived))) ?: return null
        arrived += part.tokens
        return part
    }

    // A guidance text that the run made, by its [made] identity, enters with the run's next request with its [tokens]
    // (spec 22.9.4; plan 8I); one that a sent request held already counts as it first entered.
    private fun made(made: Made, tokens: Int) {
        if (made !in presentTexts) enteringTexts.putIfAbsent(made, tokens)
    }

    // [named] as a load brings it with [with] (spec 22.6.2): an instructions file under its header, a skill under its own
    // with its version and the line of its linked files, as one bounded text within the budget of a skill.
    private fun loading(named: Named, with: Redactor): Redacted = when (named) {
        is Named.Instructions -> GuidanceText.skillText(GuidanceText.header(named.path, named.file.kind), named.file.text, emptyList(), budgets.skill, with)
        is Named.Skill -> named.skill.let { skill ->
            GuidanceText.skillText(GuidanceText.skillHeader(skill.name, skill.version, skill.path), skill.body, skill.links.map(SkillLink::file), budgets.skill, with)
        }
    }

    // A skill's linked file [link] with its [text] as a load brings it with [with], within the budget of a file.
    private fun fileLoading(link: SkillLink, text: String, with: Redactor): Redacted =
        GuidanceText.skillText(GuidanceText.skillFileHeader(link.path), text, emptyList(), budgets.file, with)

    // The scoped files that have not entered and that [matches] in one of their scopes, in the store's order.
    private fun scoped(matches: (GuidanceScope) -> Boolean): List<InstructionFile> = files.filter { file ->
        file.path !in entered && (file.applies as? Applies.Scoped)?.scopes?.any(matches) == true
    }

    // [candidates] within [budget], as one part, or null when none of them enters and none is left out.
    private fun part(candidates: List<InstructionFile>, budget: Int): Part? {
        val (kept, left) = fill(candidates, budget)
        val text = joined(kept, left) ?: return null
        return Part(Redacted.kestrel(text), kept.map { it.file.reference }).also { made(Made.Point(), it.tokens) }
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
                enteringFiles += file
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
        val lines = left.groupBy { it.kind }.toSortedMap().map { (kind, files) -> leftOut(kind, files.map { shownName(it.name, redactor) }) }
        return (listOf(texts) + lines).filter { it.isNotEmpty() }.joinToString("\n").takeIf { it.isNotEmpty() }
    }

    // The one rule of the line that names the files of [kind] that a budget left out (plan 8E): instructions load through
    // skill by name, and the memory, which skill never loads, is read through memory.
    private fun leftOut(kind: GuidanceKind, names: List<String>): String = when (kind) {
        GuidanceKind.INSTRUCTIONS -> GuidanceText.leftOut(names)
        GuidanceKind.MEMORY -> GuidanceText.leftOutMemory(names)
    }

    /**
     * The index (spec 22.6.2): the skills that the model may start, the files that load on demand and the always-on
     * files that the standing block left out, sorted by name (case folded, then exact), each `- <name>: <description>`
     * ([entry]), within the index's budget: past it, some entries show their names only, and past that one line counts
     * the rest. Which ones is decided by use, never by the name (plan 8H, "Changes to the design" 12): the least recently
     * used lose their descriptions first and are counted first ([BY_USE]), while every line that is shown keeps its place in
     * the order by name, so that the block stays stable for the caches while everything fits. Each layout is measured by a
     * trial; only the one shown is redacted by the run's redactor.
     */
    private fun index(): String? {
        val entries = indexed().sortedWith(BY_NAME)
        if (entries.isEmpty()) return null
        val ranked = entries.sortedWith(BY_USE)

        // The [full] most recently used in full, the rest of the [shown] most recently used by name, in the order by name,
        // and a line that counts the others.
        fun text(full: Int, shown: Int, with: Redactor): String {
            val inFull = ranked.take(full).toSet()
            val named = ranked.take(shown).toSet()
            val lines = entries.filter { it in named }.map { entry(it, it in inFull, with) } +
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
    private fun entry(named: Named, full: Boolean, with: Redactor): String {
        val name = "- " + shownName(named.name, with)
        if (!full) return name
        val description = named.description?.let { ScreenText.cut(with.redact(oneLine(it)), GuidanceText.DESCRIPTION_LIMIT) } ?: GuidanceText.LEFT_OUT_DESCRIPTION
        return "$name: $description"
    }

    // A name or a file as the index, a search and a load's line show it: on one line, redacted by [with].
    private fun shownName(name: String, with: Redactor): String = with.redact(oneLine(name))

    // [text] with each line break of the one line rule ([Normalizer.lines]) as a space, so that an entry of the index, a
    // search's or a name stays one line.
    private fun oneLine(text: String): String = Normalizer.lines(text).joinToString(" ")

    override fun toString(): String = "RunGuidance(files=${files.size}, skills=${skills.size}, entered=${entered.size}, started=$startedIn)"

    // A skill as its `SKILL.md` at its pinned revision.
    private val PinnedSkill.reference: GuidanceReference get() = GuidanceReference(path, revision)

    // The identity of a guidance text for spec 22.9.4's "distinct" (plan 8I), which never leaves the run: a part made at a
    // point, which holds each file once, or a load by its path, which `skill` may bring again.
    private sealed interface Made {
        class Point : Made

        data class Load(val path: String) : Made
    }

    private companion object {
        const val MAX_MATCHES = 10

        // The index's order (spec 22.6.2): by name, letter case folded, then exact.
        val BY_NAME: Comparator<Named> = compareBy({ it.name.lowercase() }, { it.name })

        // The index's rank of use (plan 8H, "Changes to the design" 12): the most recently used first, the never used last,
        // and among equals by name.
        val BY_USE: Comparator<Named> = compareBy<Named, Long?>(nullsLast(reverseOrder())) { it.lastUse }.then(BY_NAME)
    }
}
