package dev.kestrel.agent.loop

import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.Press
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal sealed interface AppErrorDialog {
    data object Crash : AppErrorDialog

    class Unresponsive(val window: Int, private val button: ScreenElement?) : AppErrorDialog {
        fun waitAction(): ScreenAction.Tap? {
            val target = button ?: return null
            val expect = Expect(target.label, target.className, target.packageName, target.editable, target.password, target.checkable)
            return ScreenAction.Tap(target.key, expect, Press.ONCE) { fresh ->
                val dialog = read(fresh) as? Unresponsive
                dialog?.window == window && dialog.button?.key == target.key
            }
        }
    }

    @Serializable
    private class Rule(val packageName: String, val crashSuffix: String, val unresponsiveSuffix: String, val waitId: String, val waitLabel: String)

    companion object {
        private val rules by lazy {
            val stream = checkNotNull(AppErrorDialog::class.java.getResourceAsStream("/app-error-dialogs.json"))
            Json.decodeFromString<List<Rule>>(stream.bufferedReader().use { it.readText() })
        }

        fun read(snapshot: ScreenSnapshot): AppErrorDialog? {
            for (window in snapshot.windows) {
                if (!window.active && !window.focused) continue
                val rule = rules.firstOrNull { it.packageName == window.packageName } ?: continue
                val elements = snapshot.elements.filter { it.windowId == window.id && it.packageName == rule.packageName }
                val titles = listOfNotNull(window.title) + elements.mapNotNull { it.label }
                fun titled(suffix: String) = titles.any { it.trimEnd().replace('’', '\'').endsWith(suffix, ignoreCase = true) }
                if (elements.any { it.viewId == rule.waitId } || titled(rule.unresponsiveSuffix)) {
                    val wait = elements.singleOrNull {
                        it.enabled && it.clickable && (it.viewId == rule.waitId || (it.viewId == null && it.label.equals(rule.waitLabel, ignoreCase = true)))
                    }
                    return Unresponsive(window.id, wait)
                }
                if (titled(rule.crashSuffix)) return Crash
            }
            return null
        }
    }
}
