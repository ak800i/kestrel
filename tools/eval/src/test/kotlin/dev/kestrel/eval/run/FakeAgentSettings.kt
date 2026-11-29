package dev.kestrel.eval.run

import dev.kestrel.eval.device.FakeAdb

/**
 * The hook agent-settings of a scripted Kestrel on [adb], the one fake of its answer: it keeps the count of the fixtures'
 * self-chat [aliases] and the owner's [choice] of the switch "Mark untrusted text" (Task 4 of plan 6C), null while he has
 * made none, stores the extras `selfChatAliases` and `datamarking`, and answers as Kestrel's hook does, whose default is
 * off.
 */
class FakeAgentSettings(adb: FakeAdb) {
    var aliases = 0
    var choice: Boolean? = null

    init {
        adb.hook("AGENT_SETTINGS") { extras ->
            extras["selfChatAliases"]?.let { text -> aliases = text.split(',').count { it.isNotBlank() } }
            extras["datamarking"]?.let { value -> choice = CHOICES.getValue(value) }
            "ownerEmails=0 viberSelfChatName=unset whatsappOwnName=unset selfChatAliases=$aliases " +
                "${Datamarking.STATE}=${Datamarking.word(choice ?: false)} ${Datamarking.CHOICE}=${Datamarking.choiceWord(choice)}"
        }
    }

    private companion object {
        val CHOICES: Map<String, Boolean?> = listOf(true, false, null).associateBy { Datamarking.value(it) }
    }
}
