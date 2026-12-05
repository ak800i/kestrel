package dev.kestrel.app.debug

import android.os.Bundle
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.privacy.settings.StoredSetting

/**
 * The hook of the owner's found contacts, the names that recent tasks found (plan 8F; spec 13.5): `FOUND_CONTACTS`
 * answers how many there are, `count=<n>`, read strictly, so that a stored value that fails its check stays as it is and
 * is answered as `count=unreadable`; with `--ez clear true` it first deletes them, as "Delete history" does, without
 * the rest of the history, and answers `cleared=yes count=<n>`. The answer is a count, never a name.
 */
internal class FoundContactsHooks(private val graph: AppGraph) {
    suspend fun run(command: String, extras: Bundle): String = when (command) {
        "FOUND_CONTACTS" -> {
            val cleared = extras.getBoolean(EXTRA_CLEAR, false)
            if (cleared) graph.recentContacts.clear()
            (if (cleared) "cleared=yes " else "") + "count=${count()}"
        }
        else -> throw HookError("unknown command '$command'")
    }

    private suspend fun count(): String = when (val stored = graph.settings.read(SettingKeys.FOUND_CONTACTS)) {
        StoredSetting.Absent -> "0"
        is StoredSetting.Value -> stored.value.size.toString()
        is StoredSetting.Unreadable -> CustomizationHookAnswers.UNREADABLE
    }

    companion object {
        val COMMANDS = setOf("FOUND_CONTACTS")
        private const val EXTRA_CLEAR = "clear"
    }
}
