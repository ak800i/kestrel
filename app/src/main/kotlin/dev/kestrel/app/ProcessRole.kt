package dev.kestrel.app

/**
 * The role of one of Kestrel's processes (plan 8F, Task 10; review round 2, N1): only the [MAIN] process builds the app's
 * graph and opens the owner's storage. An [AUXILIARY] process, such as the debug builds' conversion-death harness in
 * `dev.kestrel:conversion-death`, builds nothing at its start, so that it never opens the owner's storage, converts or
 * restores his data, or releases a grant.
 */
enum class ProcessRole {
    MAIN,
    AUXILIARY,
    ;

    companion object {
        /** [MAIN] only for the process that is named exactly as [packageName], Android's default process of the app. */
        fun of(processName: String, packageName: String): ProcessRole = if (processName == packageName) MAIN else AUXILIARY
    }
}
