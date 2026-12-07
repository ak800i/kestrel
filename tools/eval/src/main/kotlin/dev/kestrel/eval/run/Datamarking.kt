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
 *
 * The companion holds the switch's words, once for the tool: `--datamarking`, the hook's answer and its value, and the
 * lines of `compare` and of a refused `--resume` use them.
 */
class Datamarking(private val hooks: Hooks, private val restores: Restores, private val serial: String) {
    fun set(on: Boolean) {
        val read = hooks.agentSettings()[CHOICE]?.takeIf { it in CHOICES }
            ?: throw Refusal("Kestrel on $serial does not know datamarking; install a current debug build with scripts\\install.ps1 -Serial $serial.")
        val before = CHOICES.getValue(read)
        val byHand = "Run: scripts\\hook.ps1 -Serial $serial agent-settings -Datamarking ${value(before)}"
        restores.push("datamarking on $serial back to $read", byHand) {
            val answer = store(before)
            check(answer[CHOICE] == read) { "datamarking's choice is ${answer[CHOICE]}" }
        }
        val wanted = word(on)
        val answer = restores.change("datamarking $wanted on $serial", byHand) { store(on) }
        if (answer[STATE] != wanted) throw Refusal("Kestrel on $serial did not turn datamarking $wanted; it answered $STATE=${answer[STATE]}.")
    }

    private fun store(choice: Boolean?): HookAnswer = try {
        hooks.agentSettings(datamarking = value(choice))
    } catch (e: HookLost) {
        hooks.agentSettings()
    }

    /**
     * The state of the switch that Kestrel's rounds use now, on or off, by the owner's choice or Kestrel's default (plan 8I,
     * Task 5 review), which a series records for its runs; a Kestrel that does not answer it is refused.
     */
    fun current(): Boolean = state(hooks.agentSettings()[STATE].orEmpty())
        ?: throw Refusal("Kestrel on $serial does not answer the state of datamarking; install a current debug build with scripts\\install.ps1 -Serial $serial.")

    companion object {
        /** The hook's answer: the switch's state, which the rounds use, and the owner's choice. */
        const val STATE = "datamarking"
        const val CHOICE = "datamarkingChoice"

        const val ON = "on"
        const val OFF = "off"

        /** The owner's choice when he has made none, which follows Kestrel's default. */
        const val DEFAULT = "default"

        /** The switch's [state] as `--datamarking` and the hook's answer name it: on or off. */
        fun word(state: Boolean): String = if (state) ON else OFF

        /** The owner's [choice] as the hook's answer names it: on, off, or default for none. */
        fun choiceWord(choice: Boolean?): String = choice?.let(::word) ?: DEFAULT

        /** The state that [word] names, or null when it is neither on nor off. */
        fun state(word: String): Boolean? = when (word) {
            ON -> true
            OFF -> false
            else -> null
        }

        /** The value of agent-settings -Datamarking that stores [choice]: true, false, or default for none. */
        fun value(choice: Boolean?): String = choice?.toString() ?: DEFAULT

        private val CHOICES: Map<String, Boolean?> = listOf(true, false, null).associateBy(::choiceWord)
    }
}
