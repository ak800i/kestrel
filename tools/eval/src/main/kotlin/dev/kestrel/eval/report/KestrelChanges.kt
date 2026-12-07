package dev.kestrel.eval.report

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

/**
 * Change 11's rule (plan 8I): results of two installs of Kestrel describe the build that ships only when the installs'
 * commits differ in no path that the shipped Kestrel contains, that is only in the debug-only paths (the `kestrel-neutral`
 * paths and Kestrel's [DEBUG_SOURCE_SETS]), and when neither build had changes beyond them; and even then only by the
 * controller's decision in the ledger, because every evaluation run executes the debug code. [shipped] answers the paths
 * of the shipped Kestrel in which two commits differ (git's diff without the [DEBUG_ONLY] paths, `Resume.shippedChanges`),
 * or null when git cannot tell.
 */
class KestrelChanges(private val shipped: (from: String, to: String) -> List<String>?) {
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
    }
}
