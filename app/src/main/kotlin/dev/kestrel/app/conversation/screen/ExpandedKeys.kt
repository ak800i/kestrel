package dev.kestrel.app.conversation.screen

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

/**
 * The transcript's expanded rows and blocks by their keys (spec 22.2.4; plan 8B), oldest first: at most [MAX], the oldest
 * expanded dropped first, so that the state that the screen saves stays bounded. toString prints only a count.
 */
internal data class ExpandedKeys(val keys: List<String> = emptyList()) {
    /** [key] expanded, or collapsed when it was expanded. */
    fun toggled(key: String): ExpandedKeys = if (key in keys) ExpandedKeys(keys - key) else ExpandedKeys((keys + key).takeLast(MAX))

    operator fun contains(key: String): Boolean = key in keys

    override fun toString(): String = "ExpandedKeys(keys=${keys.size})"

    companion object {
        const val MAX = 200

        /** How `rememberSaveable` keeps the keys across a configuration change and the process's death. */
        val Saver: Saver<ExpandedKeys, Any> = listSaver({ it.keys }, { ExpandedKeys(it.takeLast(MAX)) })
    }
}
