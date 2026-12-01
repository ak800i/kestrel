package dev.kestrel.customization.format

import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.TaskScope

/** `applyTo` as read (spec 22.5.3). toString prints only counts. */
sealed interface ScopeRead {
    /** `**` is among its scopes, and Kestrel reads each of the others. */
    data object Always : ScopeRead

    data class Scoped(val scopes: List<GuidanceScope>) : ScopeRead {
        override fun toString(): String = "Scoped(${scopes.size})"
    }

    /** [scope] is none that Kestrel reads; the screen names it. */
    data class Unreadable(val scope: String) : ScopeRead {
        override fun toString(): String = "Unreadable(${scope.length} chars)"
    }
}

/**
 * The phone's scopes of `applyTo` (spec 22.5.3): a comma-separated list of `**`, `app:<package>` (the package may end in
 * `*` after at least one character), `task:<kind>` with the kinds of [TaskScope], and `contact:<name>`. One scope that
 * Kestrel cannot read makes the whole file "Not used", named.
 */
object Scopes {
    private const val ALWAYS = "**"
    private val PACKAGE = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*(\\.?\\*)?")

    // Every part is read first, so that `**` never hides a scope that Kestrel cannot read (spec 22.5.3).
    fun read(applyTo: String): ScopeRead {
        val parts = applyTo.split(',').map { it.trim() }
        val scopes = parts.filter { it != ALWAYS }.map { part -> scope(part) ?: return ScopeRead.Unreadable(part) }
        return if (ALWAYS in parts) ScopeRead.Always else ScopeRead.Scoped(scopes)
    }

    private fun scope(part: String): GuidanceScope? {
        val kind = part.substringBefore(':', "")
        val value = part.substringAfter(':', "").trim()
        return when (kind) {
            "app" -> GuidanceScope.App(value).takeIf { PACKAGE.matches(value) }
            "task" -> TaskScope.of(value)?.let { GuidanceScope.Task(it) }
            "contact" -> GuidanceScope.Contact(value).takeIf { value.isNotEmpty() }
            else -> null
        }
    }
}
