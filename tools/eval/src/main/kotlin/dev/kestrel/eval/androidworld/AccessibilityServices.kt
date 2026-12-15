package dev.kestrel.eval.androidworld

/**
 * The accessibility services of a benchmark task (plan 9B, decision 9): Kestrel's service and AndroidWorld's forwarder,
 * both on, as Android allows, joined with ':' in the secure setting `enabled_accessibility_services`. AndroidWorld's
 * controller sets the setting to its forwarder alone at every start and refresh, which turns Kestrel's service off, so
 * each task sets both again and records that it had to.
 */
object AccessibilityServices {
    const val KESTREL = "dev.kestrel/.app.KestrelAccessibilityService"
    const val FORWARDER = "com.google.androidenv.accessibilityforwarder/com.google.androidenv.accessibilityforwarder.AccessibilityForwarder"

    /** What a task does with [setting]: the setting with both services, and whether Kestrel's service was missing. */
    data class Change(val setting: String, val restored: Boolean)

    /** [setting] (null or "null" when unset) with Kestrel's service and, when [forwarderInstalled], the forwarder, the others kept. */
    fun both(setting: String?, forwarderInstalled: Boolean): Change {
        val current = setting?.takeUnless { it == "null" }.orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() }
        val present = current.map(::full).toSet()
        val wanted = listOfNotNull(KESTREL, FORWARDER.takeIf { forwarderInstalled })
        val joined = (current + wanted.filter { full(it) !in present }).joinToString(":")
        return Change(joined, full(KESTREL) !in present)
    }

    /** A component's full name: Android writes a service in either its short form `pkg/.Cls` or `pkg/pkg.Cls`. */
    private fun full(component: String): String {
        val (pkg, cls) = component.split('/', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return "$pkg/" + if (cls.startsWith('.')) pkg + cls else cls
    }
}
