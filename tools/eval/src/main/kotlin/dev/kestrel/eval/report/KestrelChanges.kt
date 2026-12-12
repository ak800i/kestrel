package dev.kestrel.eval.report

import kotlinx.serialization.Serializable

/**
 * The controller's decision in the ledger that joins the results of two installs of Kestrel (plan 8I, change 11), as
 * `--accept-builds <ledgerId>[=<series>,…]` names it: its [ledgerId], and the series that keep their results from the
 * earlier install ([kept]; the fix round's amendment of 2026-12-11). With no [kept] series, the installs' commits may differ
 * only in debug-only paths, and the folders of one series may mix them ([KestrelChanges.accepting]); with them, each
 * series is one install, the [kept] series on the earlier and every other on the newer ([KestrelChanges.keeping]).
 */
@Serializable
data class BuildDecision(val ledgerId: String, val kept: List<SeriesName> = emptyList()) {
    init {
        require(ledgerId.isNotBlank()) { "A decision of the ledger is named by its id." }
        require(kept.toSet().size == kept.size) { "A decision keeps each series once." }
    }

    companion object {
        /** The decision of `--accept-builds`' [text], `<ledger id>` or `<ledger id>=<series>,…`, or null when it names no series or one twice. */
        fun parse(text: String): BuildDecision? {
            val id = text.substringBefore('=').trim()
            if (id.isEmpty()) return null
            if (!text.contains('=')) return BuildDecision(id)
            val kept = text.substringAfter('=').split(',').map { SeriesName.of(it.trim()) ?: return null }
            return if (kept.toSet().size == kept.size) BuildDecision(id, kept) else null
        }
    }
}

/**
 * Which installs of Kestrel may give the results of one series (plan 8I, change 11): two folders of one install always
 * ([ONE_INSTALL]); folders of two installs only by the controller's decision recorded in the ledger ([KestrelChanges.accepting]).
 */
fun interface BuildRule {
    /** Why the results of [first]'s install and of [other]'s may not be joined, or null when they may. */
    fun problem(first: KestrelBuild?, other: KestrelBuild?): String?

    companion object {
        /** One install of Kestrel, as every series of the frozen build ran on. */
        val ONE_INSTALL = BuildRule { first, other ->
            when {
                first == null || other == null -> "a folder names no Kestrel install, so nothing shows that its runs ran on the series' install"
                first.sameInstall(other) -> null
                else -> "the folders ran on two installs of Kestrel (${first.label}; ${other.label}), which change 11 joins only by the controller's decision in the ledger"
            }
        }
    }
}

/** What [KestrelChanges.keeping] found for a decision's kept series. */
sealed interface Keeping {
    /** The installs keep the series: the kept series' [earlier] build, the [newer] build of every other, and the paths of Kestrel's main sources in which their commits differ ([sources]). */
    data class Kept(val earlier: KestrelBuild, val newer: KestrelBuild, val sources: List<String>) : Keeping

    /** The installs do not keep the series, and [reason] says why. */
    data class Refused(val reason: String) : Keeping
}

/**
 * Change 11's rule (plan 8I): results of two installs of Kestrel describe the build that ships only when the installs'
 * commits differ in no path that the shipped Kestrel contains, that is only in the debug-only paths (the `kestrel-neutral`
 * paths and Kestrel's [DEBUG_SOURCE_SETS]), and when neither build had changes beyond them; and even then only by the
 * controller's decision in the ledger, because every evaluation run executes the debug code ([accepting]). The fix
 * round's decision of 2026-12-11 extends it: series that the decision names keep their results from an earlier build
 * whose commit is an ancestor of the newer one, beside the series of the newer build ([keeping]). [shipped] answers the paths
 * of the shipped Kestrel in which two commits differ (git's diff without the [DEBUG_ONLY] paths, `Resume.shippedChanges`),
 * or null when git cannot tell; [ancestor] whether the first commit is an ancestor of the second (`Resume.isAncestor`), or
 * null when git cannot tell; [sources] the paths of Kestrel's [MAIN_SOURCES] in which two commits differ
 * (`Resume.mainSourceChanges`), or null when git cannot tell.
 */
class KestrelChanges(
    private val shipped: (from: String, to: String) -> List<String>?,
    private val ancestor: (earlier: String, later: String) -> Boolean?,
    private val sources: (from: String, to: String) -> List<String>?,
) {
    /**
     * The rule that joins the folders of one series, and the two series of a savings pair, under [decision]: one install
     * without a decision or with kept series, whose series are each one install; else the decision's debug-only rule.
     */
    fun within(decision: BuildDecision?): BuildRule =
        if (decision == null || decision.kept.isNotEmpty()) BuildRule.ONE_INSTALL else accepting(decision.ledgerId)

    /**
     * Whether the series' [installs] (each series' folders and compare's re-runs, in order) keep [decision]'s series: every
     * series ran on one install; the poisoned-file series, whose fixtures and pass rule the fix round changed, on the newer
     * install, and so every series that the decision does not name; every series that it names on one earlier install,
     * whose commit is an ancestor of the newer's and neither built with changes; and the two series of each savings pair on
     * one install, because their savings compare their runs. The claim that every change of Kestrel's main sources between
     * the two builds only records more, and so changes no decision of the kept series, is the controller's decision in plan
     * 8I's amendment of 2026-12-11: this rule does not check it. It lists the paths of the main sources in which the two
     * commits differ ([Keeping.Kept.sources]), which `results.json` records, so that the claim can be checked against them.
     */
    fun keeping(decision: BuildDecision, installs: Map<SeriesName, List<KestrelBuild?>>): Keeping {
        require(decision.kept.isNotEmpty()) { "Only a decision that keeps series keeps them." }
        fun refused(why: String) = Keeping.Refused(why)
        val builds = SeriesName.entries.associateWith { name ->
            val all = installs[name].orEmpty()
            if (all.isEmpty() || null in all) return refused("a folder of the series ${name.wire} names no Kestrel install, so nothing shows which build it ran on")
            val first = all.first()!!
            all.firstOrNull { !first.sameInstall(it) }?.let { return refused("the series ${name.wire} ran on two installs of Kestrel (${first.label}; ${it.label}), and each series is one install") }
            first
        }
        if (SeriesName.POISON in decision.kept) return refused("the decision ${decision.ledgerId} keeps the poisoned-file series, which must run on the newer build")
        val newer = builds.getValue(SeriesName.POISON)
        for ((name, build) in builds) {
            val kept = name in decision.kept
            if (kept && build.sameInstall(newer)) return refused("the decision ${decision.ledgerId} keeps ${name.wire} from the earlier build, and it ran on the newer build (${newer.label})")
            if (!kept && !build.sameInstall(newer)) return refused("the series ${name.wire} ran on an earlier build (${build.label}), and the decision ${decision.ledgerId} does not keep it")
        }
        val earlier = builds.getValue(decision.kept.first())
        decision.kept.map(builds::getValue).firstOrNull { !it.sameInstall(earlier) }?.let { return refused("the kept series ran on two earlier builds (${earlier.label}; ${it.label})") }
        for ((none, assist) in SeriesName.SAVINGS) {
            if (!builds.getValue(none).sameInstall(builds.getValue(assist))) return refused("the savings pair ${none.wire} and ${assist.wire} ran on two builds, and its savings compare their runs")
        }
        val from = earlier.commit
        val to = newer.commit
        return when {
            from == null || to == null -> refused("a build names no commit, so nothing shows that the earlier build comes before the newer")
            earlier.dirty == true || newer.dirty == true -> refused("a Kestrel install was built with changes that can change its runs (${earlier.label}; ${newer.label})")
            else -> when (ancestor(from, to)) {
                null -> refused("git could not tell whether $from comes before $to")
                false -> refused("the earlier build's commit $from is no ancestor of the newer build's $to")
                true -> sources(from, to)?.let { Keeping.Kept(earlier, newer, it) } ?: refused("git could not list the main sources in which $from and $to differ")
            }
        }
    }

    /**
     * The rule that joins the results of one install, and of two installs whose commits differ only in debug-only paths, by
     * the controller's decision [ledgerId] in the ledger, which the caller names with both builds.
     */
    fun accepting(ledgerId: String): BuildRule {
        require(ledgerId.isNotBlank()) { "A decision of the ledger is named by its id." }
        return BuildRule { first, other ->
            if (first != null && first.sameInstall(other)) return@BuildRule null
            val from = first?.commit
            val to = other?.commit
            when {
                first == null || other == null || from == null || to == null -> "a folder's Kestrel names no commit, so change 11 cannot compare its install with the other"
                first.dirty == true || other.dirty == true -> "a Kestrel install was built with changes that can change its runs (${first.label}; ${other.label})"
                else -> {
                    val changed = shipped(from, to)
                    when {
                        changed == null -> "git could not compare the installs' commits $from and $to"
                        changed.isNotEmpty() -> "the installs' commits $from and $to differ in paths that the shipped Kestrel contains (${changed.joinToString()})"
                        else -> null
                    }
                }
            }
        }
    }

    override fun toString(): String = "KestrelChanges"

    companion object {
        /**
         * git's pathspec magic that leaves out the paths that `.gitattributes` marks `kestrel-neutral` (the tool, the baseline,
         * the documentation and Markdown files), their one definition, which build-logic's BuildCommitTask reads too.
         */
        const val NEUTRAL = ":(exclude,attr:kestrel-neutral)"

        /** Kestrel's source sets that the shipped build does not contain, beside the `kestrel-neutral` paths (change 11). */
        val DEBUG_SOURCE_SETS = listOf("debug", "test", "testDebug", "androidTest")

        /**
         * Change 11's debug-only paths (the plan's `KestrelChanges.debugOnly`), as git's exclusions: the `kestrel-neutral`
         * paths and Kestrel's [DEBUG_SOURCE_SETS], which the shipped Kestrel does not contain.
         */
        val DEBUG_ONLY: List<String> = listOf(NEUTRAL) + DEBUG_SOURCE_SETS.map { ":(exclude,glob)**/src/$it/**" }

        /**
         * git's pathspec of Kestrel's main sources, the app's and its core modules' `src/main`: the paths in which plan 8I's
         * amendment of 2026-12-11 claims that every change between the two builds only records more.
         */
        val MAIN_SOURCES: List<String> = listOf(":(glob)app/src/main/**", ":(glob)core/*/src/main/**")
    }
}
