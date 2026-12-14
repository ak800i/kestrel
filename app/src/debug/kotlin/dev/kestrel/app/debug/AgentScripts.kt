package dev.kestrel.app.debug

import dev.kestrel.agent.testing.InvalidScript
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.app.debug.TestHooks.HookError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * The scripts of the hook agent-script (design D28 of sub-project 5): a JSON array of replies, which the scripted model
 * reads by its own rules. A script that it refuses is a [HookError] that names the error's kind and only what is safe to
 * answer, the reply's number and the keys ([InvalidScript]), never a text of the script; a script that is no JSON array of
 * replies names only that. `:tools:eval` checks every script of a series this way before its first run (plan 7G). A hook
 * loads a script by its name in [FOLDER] ([load]): agent-script, and `customization-eval do=skill-draft` for the skill's
 * draft (plan 8H).
 */
internal object AgentScripts {
    /** The folder of Kestrel's files that holds the scripts, `files/agent-scripts`, into which `:tools:eval` puts them. */
    const val FOLDER = "agent-scripts"

    private val NAME = Regex("[A-Za-z0-9_.-]{1,64}\\.json")

    /** The scripts in [FOLDER] of [filesDir], each read by its name off the main thread; null for a name without a file. */
    fun files(filesDir: File): suspend (String) -> String? = { name ->
        withContext(Dispatchers.IO) { File(File(filesDir, FOLDER), name).takeIf { it.isFile }?.readText() }
    }

    /**
     * The scripted model of the script [name], which the hook's extra [extra] gave, read by [read]: a [HookError] when [name]
     * is no script's name, when [read] has no such script, or when the scripted model refuses it ([model]).
     */
    suspend fun load(extra: String, name: String?, read: suspend (String) -> String?): ScriptedModel {
        val file = name?.takeIf(NAME::matches) ?: throw HookError("add --es $extra with the name of a script in files/$FOLDER, such as task.json")
        return model(read(file) ?: throw HookError("files/$FOLDER has no script $file"))
    }

    fun model(text: String): ScriptedModel {
        val replies = try {
            Json.parseToJsonElement(text).jsonArray.map { it.jsonObject }
        } catch (e: IllegalArgumentException) {
            throw HookError("the script is not a JSON array of replies")
        }
        return try {
            ScriptedModel(replies, evidence = { android.util.Log.i("KestrelAct", "fixture-evidence $it") })
        } catch (e: InvalidScript) {
            throw HookError("the script is refused (InvalidScript): ${e.message}")
        }
    }
}
