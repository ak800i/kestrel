package dev.kestrel.build.audit

/** The release audit's rule of the debug source sets' classes (plan 8E; design spec, section 16.1). */
object DebugClasses {
    /** The forbidden package prefixes of `audit/debug-only.txt`, one per line, `#` starting a comment. */
    fun parse(text: String): List<String> = text.lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }

    /** The class entries of [classes] (paths such as `dev/kestrel/app/debug/X.class`) that lie in a forbidden package. */
    fun found(classes: List<String>, forbidden: List<String>): List<String> =
        classes.filter { name -> name.endsWith(".class") && forbidden.any { name.startsWith(it) } }
}
