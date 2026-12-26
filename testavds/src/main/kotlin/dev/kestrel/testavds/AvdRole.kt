package dev.kestrel.testavds

/**
 * What a test AVD may hold: the role of its entry in the one registry of the test AVDs, scripts\lib\test-avds.json, which
 * the scripts read too (scripts\lib\TestAvds.ps1). [OWNER], kestrel-api37, holds the owner's Google account and Kestrel's
 * Copilot profile; a [CLEAN] AVD, such as kestrel-api37b, never holds either; [BENCHMARK], kestrel-aw, runs Google's
 * AndroidWorld and nothing else (plan 9B). :tools:eval decides by it where a command runs, and :devicetest where a device
 * test runs, by [serves], the rule of the scripts' Test-AvdServesNeed.
 */
enum class AvdRole(val wire: String) {
    OWNER("owner"),
    CLEAN("clean"),
    BENCHMARK("benchmark"),
    ;

    /**
     * Whether an AVD of this role may serve a run that [needs] it: an owner's run only the owner's AVD, a clean one every
     * test AVD but the benchmark AVD, and a benchmark run only the benchmark AVD, which serves nothing else.
     */
    fun serves(needs: AvdRole): Boolean = when {
        this == BENCHMARK || needs == BENCHMARK -> this == needs
        else -> needs == CLEAN || this == OWNER
    }

    companion object {
        /** The role that [wire] names in the registry, or null for a name that is no role. */
        fun named(wire: String?): AvdRole? = entries.firstOrNull { it.wire == wire }
    }
}
