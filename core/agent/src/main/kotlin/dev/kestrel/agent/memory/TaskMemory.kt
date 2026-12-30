package dev.kestrel.agent.memory

import dev.kestrel.agent.guidance.EntryUse
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryGuidance
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.loop.AppNames
import dev.kestrel.agent.loop.AppPick
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.tools.NoteDraft
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Redactor
import java.util.Locale

/**
 * One run's view of the owner's memory (spec 22.5.5; plan 8E), from the command's pinned memory ([load]) with the
 * command's own changes on top ([changed]; spec 22.5.2): the aliases and facts that the request names (at most [MAX_FACTS]) go into the run's context ([context]), and only an alias resolves a
 * name ([alias]) or counts as one ([aliasKeys]); a key that two items define counts where it comes first in the store's
 * order ([MemoryKeys.byKey]). It also keeps the run's part of the route notes (spec 22.10): the labels that the run's own
 * steps acted on per app ([acted]), and the routes of a verified finish that pass section 11.9's rules ([admitted]), which
 * the run gives to `GuidancePort.learning`. For the learning loop (spec 22.8.2; plan 8H) it keeps the entries that were
 * present in the run, each by its position in its item's entries, and the apps in whose windows a step acted
 * ([actedApps]). The facts are the owner's own words and stay unmarked; nothing here is logged.
 */
class TaskMemory(private val redactor: Redactor) {
    private var keyed: List<MemoryEntry> = emptyList()
    private var launcher: List<LauncherApp> = emptyList()
    private val used = mutableListOf<MemoryEntry>()
    private val acted = mutableMapOf<String, MutableSet<String>>()

    // Plan 8H ("Changes to the design" 7 and 24): the entries that wait for the run's next request, those that a sent
    // request held or Kestrel's code resolved, whether a request has gone, and the apps where a step acted.
    private val entering = linkedSetOf<Spot>()
    private val present = linkedSetOf<Spot>()
    private var requested = false
    private val actedIn = linkedSetOf<String>()

    // An entry by its item's path and revision and its position in that item's entries.
    private data class Spot(val path: String, val revision: String, val index: Int)

    /** The memory as the command reads it now: its pin, with its own changes on top (spec 22.5.2). */
    var files: List<MemoryFile> = emptyList()
        private set

    // [files] at the run's start, from which the run's guidance was made.
    private var started: List<MemoryFile> = emptyList()

    /** The values of the aliases and facts that the run's context holds, which typing may use as the owner's words (D13). */
    val usedValues: List<String> get() = used.mapNotNull(::valueOf)

    /** The keys of the aliases, which count as names for the run's allowance and the routines' slots (D13, D23). */
    val aliasKeys: Set<String> get() = keyed.filterIsInstance<MemoryEntry.Alias>().map { it.key }.toSet()

    /** The packages of the apps in whose windows a step of the run acted (plan 8H, "Changes to the design" 8), in order. */
    val actedApps: Set<String> get() = actedIn.toSet()

    /** Takes the command's pinned [memory] and the launcher's apps that the run may name ([launcher]). */
    fun load(memory: List<MemoryFile>, launcher: List<LauncherApp>) {
        started = memory
        this.launcher = launcher
        changed(memory)
    }

    /** The run changed the memory itself, which the command reads as [memory] from now on; what is present in it stays as it is. */
    fun changed(memory: List<MemoryFile>) {
        files = memory
        keyed = MemoryKeys.byKey(memory).values.toList()
    }

    /**
     * The aliases and facts that [request] names, at most [MAX_FACTS], as the context's part "Facts the owner saved:", his
     * own words, which `TaskText.context` redacts with the context; null when it names none. They are present once the
     * run's first request has gone.
     */
    fun context(request: String): String? {
        val words = Normalizer.words(request)
        used.clear()
        used += keyed.filter { entry -> MemoryKeys.names(words, entry.key!!) }.take(MAX_FACTS)
        enter(used)
        return used.takeIf { it.isNotEmpty() }
            ?.joinToString("\n", prefix = "$FACTS_HEADER\n") { "- ${ScreenText.quoteWhole(it.key!!)} = ${ScreenText.quoteWhole(valueOf(it)!!)}" }
    }

    /**
     * The value that an alias gives [name], for `find_contact` ("mom → contact Mama" gives "Mama"), `navigate` and a
     * routine's slot. The alias that resolves is present at once in a run whose model was asked, else from its first request
     * (plan 8H: a routine's replay that finished the task counts only the routine). With [exact], as for a routine's slot,
     * only the key's own words name it.
     */
    fun alias(name: String, exact: Boolean = false): String? {
        val aliases = keyed.filterIsInstance<MemoryEntry.Alias>()
        val alias = aliases.firstOrNull { Normalizer.normalize(it.key) == Normalizer.normalize(name) }
            ?: aliases.firstOrNull { !exact && MemoryKeys.decide(name, it.key) } ?: return null
        spot(alias)?.let { if (requested) present += it else entering += it }
        return alias.value.removePrefix("contact ").removePrefix("Contact ").trim()
    }

    /** The entries that a `memory` recall returned (plan 8H), which are present from the request after its step. */
    fun recalled(entries: List<MemoryEntry>) = enter(entries)

    /** A request that holds everything that entered so far went to the model (plan 8H, "Changes to the design" 7). */
    fun sent() {
        requested = true
        present += entering
        entering.clear()
    }

    /**
     * The entries that were present in the run (spec 22.8.2; plan 8H), each by its position in its item's entries: those of
     * the memory items whose guidance a sent request held ([guidance], by [MemoryGuidance.held]'s rule), the aliases and
     * facts of the context, the aliases that resolved and the entries that a recall returned, once each.
     */
    fun present(guidance: List<GuidanceReference>): List<EntryUse> {
        val held = guidance.flatMap { reference ->
            val file = started.firstOrNull { it.reference == reference } ?: return@flatMap emptyList()
            MemoryGuidance.held(file, started).mapNotNull(file::pinnedIndex).map { Spot(file.path, file.revision, it) }
        }
        return (held + present).distinct().map { EntryUse(it.path, it.revision, it.index) }
    }

    /** The run's own step acted on an element that the model saw named [label] (`TableEntry.viewLabel`) in [packageName] (section 11.9's admission rule). */
    fun acted(packageName: String?, label: String?) {
        if (packageName == null || label.isNullOrBlank()) return
        acted.getOrPut(packageName) { mutableSetOf() } += label
    }

    /** A step of the run acted on the screen in a window of [packageName] (plan 8H, "Changes to the design" 8). */
    fun actedIn(packageName: String) {
        actedIn += packageName
    }

    /**
     * The routes of a `FINISHED` run whose completion check passed (section 11.9; spec 22.5.7): at most
     * [MAX_ROUTES_PER_TASK] per app, each a path of the fixed verbs whose every label names, by [RoutePath.names], an
     * element that the run's own steps acted on in that app as the model saw it (or the app), unchanged by the redactor and
     * without a phone number or an e-mail address, in its one written form; one draft per route ([RoutePath.key]).
     */
    fun admitted(drafts: List<NoteDraft>): List<RouteDraft> = drafts.groupBy { it.app }.flatMap { (app, notes) ->
        val target = appFor(app) ?: return@flatMap emptyList()
        val labels = acted[target.packageName].orEmpty() + target.label
        notes.take(MAX_ROUTES_PER_TASK).mapNotNull { draft ->
            val steps = RoutePath.parse(draft.note) ?: return@mapNotNull null
            val path = RoutePath.format(steps)
            val allActed = steps.all { step -> step.label == null || labels.any { RoutePath.names(step.label, it) } }
            val clean = redactor.redact(path) == path && !PHONE.containsMatchIn(path) && !EMAIL.containsMatchIn(path)
            if (allActed && clean) RouteDraft(target.packageName, target.label, path, target.versionName, Locale.getDefault().toLanguageTag()) else null
        }.distinctBy { RoutePath.key(it.path) }
    }

    private fun valueOf(entry: MemoryEntry): String? = when (entry) {
        is MemoryEntry.Alias -> entry.value
        is MemoryEntry.Fact -> entry.value
        is MemoryEntry.Note -> null
    }

    // [entries] go into the run's next request, which makes them present.
    private fun enter(entries: List<MemoryEntry>) {
        entering += entries.mapNotNull(::spot)
    }

    // Where [entry] is in the pinned memory: the same entry object, so that two equal entries of a file stay apart. An entry
    // that the command itself wrote is nowhere there: a use of it in the task that made it proves nothing of its worth.
    private fun spot(entry: MemoryEntry): Spot? = files.firstNotNullOfOrNull { file ->
        file.entries.indexOfFirst { it === entry }.takeIf { it >= 0 }?.let(file::pinnedIndex)?.let { Spot(file.path, file.revision, it) }
    }

    // The app that a note names, by the one rule that names an installed app; a name that fits several apps names none.
    private fun appFor(name: String): LauncherApp? = (AppNames.resolve(name, launcher) as? AppPick.One)?.app

    override fun toString(): String =
        "TaskMemory(files=${files.size}, keyed=${keyed.size}, used=${used.size}, present=${present.size}, actedApps=${actedIn.size})"

    companion object {
        const val MAX_FACTS = 20
        const val MAX_ROUTES_PER_TASK = 3
        const val FACTS_HEADER = "Facts the owner saved:"
        private val PHONE = Regex("""\+?\d[\d \-]{5,}\d""")
        private val EMAIL = Regex("""[^\s@"]+@[^\s@"]+\.[^\s@"]+""")
    }
}
