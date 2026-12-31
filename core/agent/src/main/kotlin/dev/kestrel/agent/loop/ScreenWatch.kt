package dev.kestrel.agent.loop

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.port.ScreenPort
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.ScreenCondition
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** One read at a time, on the page the model saw. Never feed intermediate screens into the task's vault or quoted texts. */
internal class ScreenWatch(
    private val call: AgentCall.WaitForScreen,
    private val start: ScreenSnapshot,
    private val settings: AgentSettings,
    private val screen: ScreenPort,
) {
    private val window = ScreenTree.frontWindow(start)
    private val label = clean(call.text)
    private val initial by lazy { labels(start) }

    private enum class Reading { MATCH, WAIT, LOST }

    private var decision = Reading.WAIT

    fun refusal(): String? = when {
        window?.active != true || window.packageName == null || settings.closed(window.packageName) -> "there is no active app page to watch"
        label.isBlank() -> "give a visible label"
        call.condition == ScreenCondition.DISAPPEARS && !initial.found -> "the label to watch for disappearance is not on this page"
        else -> null
    }

    suspend fun await(time: WaitTime) {
        decision = withTimeoutOrNull(time.left()) {
            var result = Reading.WAIT
            val watched = screen.watchScreen { changes -> result = checkUntilDecided(changes, time) }
            if (watched) result else Reading.LOST
        } ?: Reading.WAIT
    }

    private suspend fun checkUntilDecided(changes: StateFlow<Long>, time: WaitTime): Reading {
        var matched = false
        while (time.left() > 0) {
            val version = changes.value
            val reading = read(screen.reread())
            if (reading == Reading.LOST) return reading
            if (time.left() == 0L) break
            if (matched && reading == Reading.MATCH) return reading
            matched = reading == Reading.MATCH
            // A burst gives one wake-up. Sampling the version before the read also catches changes during the read.
            delay(CONFIRM_MILLIS)
            if (!matched) withTimeoutOrNull(POLL_MILLIS - CONFIRM_MILLIS) { changes.first { it != version } }
        }
        return Reading.WAIT
    }

    /** Null means the task must not expose this screen, even if the original page just came back. */
    fun confirmed(after: ScreenSnapshot): Boolean? {
        if (decision == Reading.LOST) return null
        return when (read(after)) {
            Reading.LOST -> null
            Reading.WAIT -> false
            Reading.MATCH -> decision == Reading.MATCH
        }
    }

    private fun read(snapshot: ScreenSnapshot?): Reading {
        val front = snapshot?.let(ScreenTree::frontWindow) ?: return Reading.LOST
        if (window == null || !front.active || front.id != window.id || front.packageName != window.packageName) return Reading.LOST
        val labels = labels(snapshot)
        if (!Changes.samePage(start, snapshot)) {
            // On a small page, one new label can be more than a fifth of the entire layout.
            if (initial.found == labels.found || !labels.readable || !Changes.samePage(start, snapshot, initial.keys, labels.keys)) return Reading.LOST
        }
        val met = when (call.condition) {
            ScreenCondition.APPEARS -> labels.found
            ScreenCondition.DISAPPEARS -> labels.readable && !labels.found
            ScreenCondition.ENABLED -> labels.controls.singleOrNull() == true
            ScreenCondition.DISABLED -> labels.controls.singleOrNull() == false
        }
        return if (met) Reading.MATCH else Reading.WAIT
    }

    private class Labels {
        var readable = false
        val keys = mutableSetOf<String>()
        val found: Boolean get() = keys.isNotEmpty()
        val controls = mutableListOf<Boolean>()
    }

    private fun labels(snapshot: ScreenSnapshot): Labels {
        val labels = Labels()
        val window = window ?: return labels
        val vault = Vault()
        try {
            val builder = ObservationBuilder(Redactor(vault), settings.agentFree, settings.quoting)
            builder.plainLabels(snapshot) { element, texts ->
                if (element.windowId != window.id || element.packageName != window.packageName || texts.isEmpty()) return@plainLabels
                labels.readable = true
                if (texts.none { clean(it).equals(label, ignoreCase = true) }) return@plainLabels
                labels.keys += element.key
                if (element.clickable || element.checkable || element.longClickable) labels.controls += element.enabled
            }
            return labels
        } finally {
            vault.clear()
        }
    }

    private companion object {
        const val CONFIRM_MILLIS = 500L
        const val POLL_MILLIS = 5_000L
        val SPACES = Regex("\\s+")

        fun clean(text: String) = Normalizer.visible(text).trim().replace(SPACES, " ")
    }
}
