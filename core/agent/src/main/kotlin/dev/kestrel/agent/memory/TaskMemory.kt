package dev.kestrel.agent.memory

import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.port.MemoryStore
import dev.kestrel.agent.tools.NoteDraft
import dev.kestrel.commands.text.NamePick
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.commands.text.Pick
import dev.kestrel.safety.Redactor
import java.util.Locale

/**
 * One run's view of the owner's memory (spec 22.5.5; plan 8E), from the command's pinned memory ([load]): the aliases and
 * facts that the request names (at most [MAX_FACTS]) go into the run's context ([context]), and only an alias resolves a
 * name ([alias]) or counts as one ([aliasKeys]); a key that two items define counts where it comes first in the store's
 * order ([MemoryKeys.byKey]). It also keeps the run's part of the route notes (spec 22.10): the labels that the run's own
 * steps acted on per app ([acted]), and the routes of a verified finish that pass section 11.9's rules ([admitted]), which
 * the run gives to `GuidancePort.learning`, and records the contacts that `find_contact` found in [store], where they stay
 * until plan 8F (D32 item 44). The facts are the owner's own words and stay unmarked; nothing here is logged.
 */
class TaskMemory(private val store: MemoryStore, private val redactor: Redactor) {
    private var keyed: List<MemoryEntry> = emptyList()
    private var launcher: List<LauncherApp> = emptyList()
    private val used = mutableListOf<MemoryEntry>()
    private val acted = mutableMapOf<String, MutableSet<String>>()

    /** The pinned memory that [load] took. */
    var files: List<MemoryFile> = emptyList()
        private set

    /** The values of the aliases and facts that the run's context holds, which typing may use as the owner's words (D13). */
    val usedValues: List<String> get() = used.mapNotNull(::valueOf)

    /** The keys of the aliases, which count as names for the run's allowance and the routines' slots (D13, D23). */
    val aliasKeys: Set<String> get() = keyed.filterIsInstance<MemoryEntry.Alias>().map { it.key }.toSet()

    /** Takes the command's pinned [memory] and the launcher's apps that the run may name ([launcher]). */
    fun load(memory: List<MemoryFile>, launcher: List<LauncherApp>) {
        files = memory
        keyed = MemoryKeys.byKey(memory).values.toList()
        this.launcher = launcher
    }

    /**
     * The aliases and facts that [request] names, at most [MAX_FACTS], as the context's part "Facts the owner saved:", his
     * own words, which `TaskText.context` redacts with the context; null when it names none.
     */
    fun context(request: String): String? {
        val words = Normalizer.words(request)
        used.clear()
        used += keyed.filter { entry -> MemoryKeys.names(words, entry.key!!) }.take(MAX_FACTS)
        return used.takeIf { it.isNotEmpty() }
            ?.joinToString("\n", prefix = "$FACTS_HEADER\n") { "- ${ScreenText.quoteWhole(it.key!!)} = ${ScreenText.quoteWhole(valueOf(it)!!)}" }
    }

    /** The value that an alias gives [name], for `find_contact` ("mom → contact Mama" gives "Mama") and `navigate`. */
    fun alias(name: String): String? {
        val alias = keyed.filterIsInstance<MemoryEntry.Alias>().firstOrNull { MemoryKeys.decide(name, it.key) } ?: return null
        return alias.value.removePrefix("contact ").removePrefix("Contact ").trim()
    }

    /** The run's own step acted on an element that the model saw named [label] (`TableEntry.viewLabel`) in [packageName] (section 11.9's admission rule). */
    fun acted(packageName: String?, label: String?) {
        if (packageName == null || label.isNullOrBlank()) return
        acted.getOrPut(packageName) { mutableSetOf() } += label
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

    /** The contacts that a `find_contact` result named (D32 item 44), which `DataSteps` records as before plan 8E. */
    suspend fun foundContacts(names: List<String>) {
        if (names.isNotEmpty()) store.addFoundContacts(names)
    }

    private fun valueOf(entry: MemoryEntry): String? = when (entry) {
        is MemoryEntry.Alias -> entry.value
        is MemoryEntry.Fact -> entry.value
        is MemoryEntry.Note -> null
    }

    private fun appFor(name: String): LauncherApp? =
        launcher.firstOrNull { it.packageName == name } ?: (NamePick.pick(name, launcher, { it.label }, { false }) as? Pick.One)?.item

    override fun toString(): String = "TaskMemory(files=${files.size}, keyed=${keyed.size}, used=${used.size})"

    companion object {
        const val MAX_FACTS = 20
        const val MAX_ROUTES_PER_TASK = 3
        const val FACTS_HEADER = "Facts the owner saved:"
        private val PHONE = Regex("""\+?\d[\d \-]{5,}\d""")
        private val EMAIL = Regex("""[^\s@"]+@[^\s@"]+\.[^\s@"]+""")
    }
}
