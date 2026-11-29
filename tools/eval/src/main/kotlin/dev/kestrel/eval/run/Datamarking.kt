package dev.kestrel.eval.run

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.Hooks

/**
 * The switch "Mark untrusted text" for one series (design D12 and D13 of sub-project 6; plan 6C): [set] reads the
 * device's choice (on, off, or none, which follows Kestrel's default) through the hook agent-settings, pushes the restore
 * of that choice before it changes anything, and then stores the series' state through [Restores.change], so that the
 * device keeps its own choice, or the default, however the command ends. A lost answer is read back, never sent again
 * (design D3). A Kestrel that does not know the switch is refused before any change.
 */
class Datamarking(private val hooks: Hooks, private val restores: Restores, private val serial: String) {
    fun set(on: Boolean) {
        val before = hooks.agentSettings()[CHOICE]?.takeIf { it in WIRE }
            ?: throw Refusal("Kestrel on $serial does not know datamarking; install a current debug build with scripts\\install.ps1 -Serial $serial.")
        val back = WIRE.getValue(before)
        val byHand = "Run: scripts\\hook.ps1 -Serial $serial agent-settings -Datamarking $back"
        restores.push("datamarking on $serial back to $before", byHand) {
            val answer = store(back)
            check(answer[CHOICE] == before) { "datamarking's choice is ${answer[CHOICE]}" }
        }
        val wanted = if (on) "on" else "off"
        val answer = restores.change("datamarking $wanted on $serial", byHand) { store(on.toString()) }
        if (answer[STATE] != wanted) throw Refusal("Kestrel on $serial did not turn datamarking $wanted; it answered datamarking=${answer[STATE]}.")
    }

    private fun store(value: String): HookAnswer = try {
        hooks.agentSettings(datamarking = value)
    } catch (e: HookLost) {
        hooks.agentSettings()
    }

    private companion object {
        const val STATE = "datamarking"
        const val CHOICE = "datamarkingChoice"

        /** The hook's answer for a choice, and the value of agent-settings -Datamarking that stores it again. */
        val WIRE = mapOf("on" to "true", "off" to "false", "default" to "default")
    }
}
