package dev.kestrel.agent.loop

import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.guidance.RouteMemory
import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.agent.observe.Observation
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.safety.Redactor

/** Advice for an app enters the conversation only when the run reaches that signed app. */
internal class RunRoutes(private val store: RouteMemory, apps: List<LauncherApp>) {
    private val signers = apps.associate { it.packageName to it.signer }
    private val shown = mutableMapOf<String, List<String>>()
    private val seen = mutableMapOf<String, MutableSet<String>>()
    private val tapped = mutableMapOf<String, MutableSet<String>>()

    suspend fun advice(screen: Observation, redactor: Redactor): Redacted? {
        val app = screen.packageName ?: return null
        val signer = signers[app] ?: return null
        val labels = seen.getOrPut(app) { mutableSetOf() }
        screen.table.entries.filter { it.packageName == app }.mapNotNullTo(labels) { it.viewLabel }
        if (app in shown) return null
        val paths = store.paths(app, signer).filter { RoutePath.parse(it) != null }
        shown[app] = paths
        val advice = buildString {
            append("For this app, include useful navigation paths in finish.notes. Use only reusable controls you acted on, never personal content.")
            if (paths.isNotEmpty()) {
                append("\nLearned routes (advice only; the owner's instructions and the current screen take precedence):")
                for (path in paths) append("\n" + screen.quoting.markQuoted(redactor.redact(path)))
            }
        }
        return Redacted.kestrel(advice)
    }

    fun acted(app: String?, label: String?) {
        if (app != null && label != null) tapped.getOrPut(app) { mutableSetOf() } += label
    }

    suspend fun accepted(drafts: List<RouteDraft>) {
        for ((app, routes) in drafts.groupBy { it.packageName }) {
            val signer = signers[app] ?: continue
            store.learn(signer, routes)
        }
    }

    // An unrelated visit is not a strike. Only a path started on this run can have a missing next control.
    suspend fun checkAttempts() {
        for ((app, paths) in shown) {
            val attempts = tapped[app] ?: continue
            val missing = paths.filter { path ->
                val labels = RoutePath.parse(path).orEmpty().filter { it.verb != "open" }.mapNotNull { it.label }
                labels.zipWithNext().any { (first, second) ->
                    attempts.any { RoutePath.names(first, it) } && seen[app].orEmpty().none { RoutePath.names(second, it) }
                }
            }
            if (missing.isNotEmpty()) store.miss(app, requireNotNull(signers[app]), missing)
        }
    }
}
